package com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import com.gtnewhorizons.voxyangelica.client.RenderStatistics;
import com.gtnewhorizons.voxyangelica.client.config.VoxyConfig;
import com.gtnewhorizons.voxyangelica.client.core.AbstractRenderPipeline;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.AutoBindingShader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderLoader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.client.core.rendering.building.RenderGenerationService;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.DownloadStream;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.PrintfDebugUtil;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.UploadStream;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;

import java.util.List;

import static com.gtnewhorizons.voxyangelica.client.core.rendering.util.PrintfDebugUtil.PRINTF_processor;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL12.GL_UNPACK_IMAGE_HEIGHT;
import static org.lwjgl.opengl.GL12.GL_UNPACK_SKIP_IMAGES;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.glActiveTexture;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL30.*;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glDeleteSamplers;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33.glSamplerParameteri;
import static org.lwjgl.opengl.GL42.GL_BUFFER_UPDATE_BARRIER_BIT;
import static org.lwjgl.opengl.GL42.GL_COMMAND_BARRIER_BIT;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;
import static org.lwjgl.opengl.GL43.GL_DISPATCH_INDIRECT_BUFFER;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BARRIER_BIT;
import static org.lwjgl.opengl.GL43.glDispatchCompute;
import static org.lwjgl.opengl.GL43.glDispatchComputeIndirect;

// TODO: swap to persistent gpu threads instead of dispatching MAX_ITERATIONS of compute layers
public class HierarchicalOcclusionTraverser {
    public static final boolean HIERARCHICAL_SHADER_DEBUG = System.getProperty("voxy.hierarchicalShaderDebug", "false").equals("true");

    public static final int MAX_REQUEST_QUEUE_SIZE = 50;
    public static final int MAX_QUEUE_SIZE = 200_000;


    private static final int MAX_ITERATIONS = WorldEngine.MAX_LOD_LAYER+1;
    private static final int LOCAL_WORK_SIZE_BITS = 5;

    private final AsyncNodeManager nodeManager;
    private final NodeCleaner nodeCleaner;
    private final RenderGenerationService meshGen;

    private final GlBuffer requestBuffer;

    private final GlBuffer nodeBuffer;
    private final GlBuffer uniformBuffer = new GlBuffer(1024).zero();
    private final GlBuffer statisticsBuffer = new GlBuffer(1024).zero();


    private int topNodeCount;
    private static long lastTravDiag;
    private static long lastEmptyDiag;
    private static long lastRlDiag;

    public int getTopNodeCount() {
        return this.topNodeCount;
    }
    private final Int2IntOpenHashMap topNode2idxMapping = new Int2IntOpenHashMap();
    private final int[] idx2topNodeMapping = new int[MAX_QUEUE_SIZE];
    private final GlBuffer topNodeIds = new GlBuffer(MAX_QUEUE_SIZE*4).zero();
    private final GlBuffer queueMetaBuffer = new GlBuffer(4*4*MAX_ITERATIONS).zero();
    private final GlBuffer scratchQueueA = new GlBuffer(MAX_QUEUE_SIZE*4).zero();
    private final GlBuffer scratchQueueB = new GlBuffer(MAX_QUEUE_SIZE*4).zero();

    private static int BINDING_COUNTER = 1;
    private static final int SCENE_UNIFORM_BINDING = BINDING_COUNTER++;
    private static final int REQUEST_QUEUE_BINDING = BINDING_COUNTER++;
    private static final int RENDER_QUEUE_BINDING = BINDING_COUNTER++;
    private static final int NODE_DATA_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_INDEX_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_META_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_SOURCE_BINDING = BINDING_COUNTER++;
    private static final int NODE_QUEUE_SINK_BINDING = BINDING_COUNTER++;
    private static final int RENDER_TRACKER_BINDING = BINDING_COUNTER++;
    private static final int STATISTICS_BUFFER_BINDING = BINDING_COUNTER++;

    private final int hizSampler = glGenSamplers();

    private AutoBindingShader traversal;

    private AbstractRenderPipeline pipeline;

    public HierarchicalOcclusionTraverser(AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, RenderGenerationService meshGen) {
        this.nodeCleaner = nodeCleaner;
        this.nodeManager = nodeManager;
        this.meshGen = meshGen;
        com.gtnewhorizons.voxyangelica.common.Logger.info("Traverser: allocating request buffer");
        this.requestBuffer = new GlBuffer(MAX_REQUEST_QUEUE_SIZE*8L+8).zero();
        com.gtnewhorizons.voxyangelica.common.Logger.info("Traverser: allocating node buffer");
        this.nodeBuffer = new GlBuffer(nodeManager.maxNodeCount*16L).fill(-1);
        com.gtnewhorizons.voxyangelica.common.Logger.info("Traverser: ready");


        glSamplerParameteri(this.hizSampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glSamplerParameteri(this.hizSampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(this.hizSampler, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(this.hizSampler, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);

        this.topNode2idxMapping.defaultReturnValue(-1);
        this.nodeManager.setTLNAddRemoveCallbacks(this::addTLN, this::remTLN);
    }

    public void lateStageCompile(AbstractRenderPipeline pipeline) {
        String taa = pipeline.taaFunction("getTAA");
        var scr = ShaderLoader.parse("voxy:lod/hierarchical/traversal_dev.comp");
        if (taa != null) {
            scr += "\n\n\n" + taa;
            this.pipeline = pipeline;
        }
        this.traversal = Shader.makeAuto(PRINTF_processor)
            .apply(pipeline.properties::apply)
            .defineIf("DEBUG", HIERARCHICAL_SHADER_DEBUG)
            .define("MAX_ITERATIONS", MAX_ITERATIONS)
            .define("LOCAL_SIZE_BITS", LOCAL_WORK_SIZE_BITS)
            .define("MAX_REQUEST_QUEUE_SIZE", MAX_REQUEST_QUEUE_SIZE)

            .define("HIZ_BINDING", 0)

            .define("SCENE_UNIFORM_BINDING", SCENE_UNIFORM_BINDING)
            .define("REQUEST_QUEUE_BINDING", REQUEST_QUEUE_BINDING)
            .define("RENDER_QUEUE_BINDING", RENDER_QUEUE_BINDING)
            .define("NODE_DATA_BINDING", NODE_DATA_BINDING)

            .define("NODE_QUEUE_INDEX_BINDING", NODE_QUEUE_INDEX_BINDING)
            .define("NODE_QUEUE_META_BINDING", NODE_QUEUE_META_BINDING)
            .define("NODE_QUEUE_SOURCE_BINDING", NODE_QUEUE_SOURCE_BINDING)
            .define("NODE_QUEUE_SINK_BINDING", NODE_QUEUE_SINK_BINDING)

            .define("RENDER_TRACKER_BINDING", RENDER_TRACKER_BINDING)

            .defineIf("HAS_STATISTICS", RenderStatistics.enabled)
            .defineIf("STATISTICS_BUFFER_BINDING", RenderStatistics.enabled, STATISTICS_BUFFER_BINDING)

            .defineIf("TAA", taa != null)

            .addSource(ShaderType.COMPUTE, scr)
            .compile();


        this.traversal
                .ubo("SCENE_UNIFORM_BINDING", this.uniformBuffer)
                .ssbo("REQUEST_QUEUE_BINDING", this.requestBuffer)
                .ssbo("NODE_DATA_BINDING", this.nodeBuffer)
                .ssbo("NODE_QUEUE_META_BINDING", this.queueMetaBuffer)
                .ssbo("RENDER_TRACKER_BINDING", this.nodeCleaner.visibilityBuffer)
                .ssboIf("STATISTICS_BUFFER_BINDING", this.statisticsBuffer);
    }

    private void addTLN(int id) {
        int aid = this.topNodeCount++;
        if (this.topNodeCount > this.topNodeIds.size()/4) {
            throw new IllegalStateException("Top level node count greater than capacity");
        }

        long ptr = UploadStream.INSTANCE.upload(this.topNodeIds, aid * 4L, 4);
        UnsafeUtil.memPutInt(ptr, id);

        if (this.topNode2idxMapping.put(id, aid) != -1) {
            throw new IllegalStateException();
        }
        this.idx2topNodeMapping[aid] = id;
    }

    private void remTLN(int id) {
        int idx = this.topNode2idxMapping.remove(id);
        this.topNodeCount--;
        if (idx == -1) {
            throw new IllegalStateException();
        }

        if (idx == this.topNodeCount) {
            return;
        }

        int endTLNId = this.idx2topNodeMapping[this.topNodeCount];
        this.idx2topNodeMapping[idx] = endTLNId;
        if (this.topNode2idxMapping.put(endTLNId, idx) == -1)
            throw new IllegalStateException();

        long ptr = UploadStream.INSTANCE.upload(this.topNodeIds, idx * 4L, 4);
        UnsafeUtil.memPutInt(ptr, endTLNId);
    }

    private static void setFrustum(Viewport<?> viewport, long ptr) {
        for (int i = 0; i < 6; i++) {
            var plane = viewport.frustumPlanes[i];
            plane.getToAddress(ptr); ptr += 4*4;
        }
    }

    private void uploadUniform(Viewport<?> viewport) {
        long ptr = UploadStream.INSTANCE.upload(this.uniformBuffer, 0, 1024);

        viewport.MVP.getToAddress(ptr); ptr += 4*4*4;

        viewport.section.getToAddress(ptr); ptr += 4*3;

        UnsafeUtil.memPutInt(ptr, viewport.hiZBuffer.getPackedLevels()); ptr += 4;

        viewport.innerTranslation.getToAddress(ptr); ptr += 4*3;

        final float screenspaceAreaDecreasingSize = VoxyConfig.CONFIG.subDivisionSize*VoxyConfig.CONFIG.subDivisionSize;
        UnsafeUtil.memPutFloat(ptr, (float) (screenspaceAreaDecreasingSize) /(viewport.width*viewport.height)); ptr += 4;

        setFrustum(viewport, ptr); ptr += 4*4*6;

        UnsafeUtil.memPutInt(ptr, (int) (viewport.getRenderList().size()/4-1)); ptr += 4;

        UnsafeUtil.memPutInt(ptr, this.nodeCleaner.visibilityId); ptr += 4;

        {
            final double TARGET_COUNT = 4000;
            double iFillness = Math.max(0, (TARGET_COUNT - this.meshGen.getTaskCount()) / TARGET_COUNT);
            iFillness = Math.pow(iFillness, 2);
            final int requestSize = (int) Math.ceil(iFillness * MAX_REQUEST_QUEUE_SIZE);
            UnsafeUtil.memPutInt(ptr, Math.max(0, Math.min(MAX_REQUEST_QUEUE_SIZE, requestSize)));ptr += 4;
        }

        UnsafeUtil.memPutFloat(ptr, (float) Math.pow(VoxyConfig.CONFIG.sectionRenderDistance*16*32,2));ptr += 4;


    }

    private void bindings(Viewport<?> viewport) {
        glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, this.queueMetaBuffer.id);

        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, viewport.hiZBuffer.getHizTextureId());
        glBindSampler(0, this.hizSampler);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, RENDER_QUEUE_BINDING, viewport.getRenderList().id);
    }

    public void doTraversal(Viewport<?> viewport) {
        long now = System.currentTimeMillis();
        if (this.topNodeCount == 0) {
            if (now - lastEmptyDiag > 5000) {
                lastEmptyDiag = now;
                Logger.info("VOXYTRAV empty topNodeCount=0"
                        + " viewport=" + viewport.width + "x" + viewport.height
                        + " cam=" + String.format("%.1f,%.1f,%.1f", viewport.cameraX, viewport.cameraY, viewport.cameraZ)
                        + " section=" + viewport.section + " frameId=" + viewport.frameId
                        + " hiz=0x" + Integer.toHexString(viewport.hiZBuffer.getPackedLevels()));
            }
        } else if (now - lastTravDiag > 5000) {
            lastTravDiag = now;
            Logger.info("VOXYTRAV topNodes=" + this.topNodeCount
                    + " viewport=" + viewport.width + "x" + viewport.height
                    + " cam=" + String.format("%.1f,%.1f,%.1f", viewport.cameraX, viewport.cameraY, viewport.cameraZ)
                    + " section=" + viewport.section + " frameId=" + viewport.frameId
                    + " hiz=0x" + Integer.toHexString(viewport.hiZBuffer.getPackedLevels())
                    + " proj[m00=" + String.format("%.4f", viewport.projection.m00())
                    + ",m11=" + String.format("%.4f", viewport.projection.m11()) + "]"
                    + " cullF=" + com.gtnewhorizons.voxyangelica.client.RenderStatistics.cullFailFrustum
                    + " cullH=" + com.gtnewhorizons.voxyangelica.client.RenderStatistics.cullFailHiz);
        }
        this.uploadUniform(viewport);

        this.traversal.bind();
        this.bindings(viewport);

        if (this.pipeline != null) this.pipeline.bindUniforms();

        PrintfDebugUtil.bind();

        if (RenderStatistics.enabled) {
            this.statisticsBuffer.zero();
        }

        //Clear the render output counter - use state-based instead of DSA
        long ptr = UploadStream.INSTANCE.upload(viewport.getRenderList(), 0, 4);
        UnsafeUtil.memPutInt(ptr, 0);
        UploadStream.INSTANCE.commit();

        this.traverseInternal();

        //TEMP DIAG: synchronous render-list readback to split "traversal emits
        //0" (rlCount==0 here) from "cull/cmdgen eats it" (rlCount>0 here but
        //VOXYCMDC==0 next frame). Throttled: glFinish stalls the pipeline.
        if (now - lastRlDiag > 5000) {
            lastRlDiag = now;
            try {
                org.lwjgl.opengl.GL42.glMemoryBarrier(org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BARRIER_BIT
                        | org.lwjgl.opengl.GL42.GL_COMMAND_BARRIER_BIT);
                org.lwjgl.opengl.GL11.glFinish();
                java.nio.ByteBuffer rl = org.lwjgl.BufferUtils.createByteBuffer(4);
                org.lwjgl.opengl.GL15.glBindBuffer(0x8C8D, viewport.getRenderList().id);
                org.lwjgl.opengl.GL15.glGetBufferSubData(0x8C8D, 0, rl);
                org.lwjgl.opengl.GL15.glBindBuffer(0x8C8D, 0);
                int rlCount = rl.getInt(0);
                Logger.info("VOXYRL renderList=" + rlCount + " topNodes=" + this.topNodeCount
                        + " frameId=" + viewport.frameId
                        + " visId=" + this.nodeCleaner.visibilityId);
            } catch (Throwable t) {
                Logger.warn("VOXYRL failed: " + t);
            }
        }

        this.downloadResetRequestQueue();

        if (RenderStatistics.enabled) {
            DownloadStream.INSTANCE.download(this.statisticsBuffer, down->{
                for (int i = 0; i < MAX_ITERATIONS; i++) {
                    RenderStatistics.hierarchicalTraversalCounts[i] = UnsafeUtil.memGetInt(down.address+i*4L);
                }

                for (int i = 0; i < MAX_ITERATIONS; i++) {
                    RenderStatistics.hierarchicalRenderSections[i] = UnsafeUtil.memGetInt(down.address+MAX_ITERATIONS*4L+i*4L);
                }

                RenderStatistics.cullFailFrustum = UnsafeUtil.memGetInt(down.address+MAX_ITERATIONS*8L);
                RenderStatistics.cullFailHiz = UnsafeUtil.memGetInt(down.address+MAX_ITERATIONS*8L+4L);
            });
        }

        glBindSampler(0, 0);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, 0);
    }

    private void traverseInternal() {
        {
            glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
            glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0);
            glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
            glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
            glPixelStorei(GL_UNPACK_SKIP_IMAGES, 0);
        }

        int firstDispatchSize = (this.topNodeCount+(1<<LOCAL_WORK_SIZE_BITS)-1)>>LOCAL_WORK_SIZE_BITS;
        {
            long ptr = UploadStream.INSTANCE.upload(this.queueMetaBuffer, 0, 16*MAX_ITERATIONS);
            UnsafeUtil.memPutInt(ptr +  0, firstDispatchSize);
            UnsafeUtil.memPutInt(ptr +  4, 1);
            UnsafeUtil.memPutInt(ptr +  8, 1);
            UnsafeUtil.memPutInt(ptr + 12, this.topNodeCount);
            for (int i = 1; i < MAX_ITERATIONS; i++) {
                UnsafeUtil.memPutInt(ptr + (i*16)+ 0, 0);
                UnsafeUtil.memPutInt(ptr + (i*16)+ 4, 1);
                UnsafeUtil.memPutInt(ptr + (i*16)+ 8, 1);
                UnsafeUtil.memPutInt(ptr + (i*16)+12, 0);
            }
            UploadStream.INSTANCE.commit();
        }

        glUniform1ui(NODE_QUEUE_INDEX_BINDING, 0);

        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, NODE_QUEUE_SOURCE_BINDING, this.topNodeIds.id);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, NODE_QUEUE_SINK_BINDING, this.scratchQueueB.id);

        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_COMMAND_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT);
        if (firstDispatchSize!=0) {
            glDispatchCompute(firstDispatchSize, 1,1);
        }
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_COMMAND_BARRIER_BIT);

        for (int iter = 1; iter < MAX_ITERATIONS; iter++) {
            glUniform1ui(NODE_QUEUE_INDEX_BINDING, iter);

            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, NODE_QUEUE_SOURCE_BINDING, ((iter & 1) == 0 ? this.scratchQueueA : this.scratchQueueB).id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, NODE_QUEUE_SINK_BINDING, ((iter & 1) == 0 ? this.scratchQueueB : this.scratchQueueA).id);

            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT | GL_COMMAND_BARRIER_BIT);

            glDispatchComputeIndirect(iter * 4 * 4);
        }

        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT | GL_COMMAND_BARRIER_BIT);
    }


    private void downloadResetRequestQueue() {
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        DownloadStream.INSTANCE.download(this.requestBuffer, this::forwardDownloadResult);
        // Clear the request count
        long ptr = UploadStream.INSTANCE.upload(this.requestBuffer, 0, 4);
        UnsafeUtil.memPutInt(ptr, 0);
        UploadStream.INSTANCE.commit();
    }

    private void forwardDownloadResult(long ptr, long size) {
        int count = UnsafeUtil.memGetInt(ptr);ptr += 8;
        if (count < 0 || count > 50000) {
            Logger.error(new IllegalStateException("Count unexpected extreme value: " + count + " things may get weird"));
            return;
        }
        if (count > (this.requestBuffer.size()>>3)-1) {
            count = (int) ((this.requestBuffer.size()>>3)-1);
        }
        if (count != 0) {
            var buffer = new MemoryBuffer(count*8L+8).cpyFrom(ptr-8);
            UnsafeUtil.memPutInt(buffer.address, count);
            this.nodeManager.submitRequestBatch(buffer);
        }
    }

    public GlBuffer getNodeBuffer() {
        return this.nodeBuffer;
    }

    public void free() {
        if (this.traversal != null) this.traversal.free();
        this.requestBuffer.free();
        this.nodeBuffer.free();
        this.uniformBuffer.free();
        this.statisticsBuffer.free();
        this.queueMetaBuffer.free();
        this.topNodeIds.free();
        this.scratchQueueA.free();
        this.scratchQueueB.free();
        glDeleteSamplers(this.hizSampler);
    }

    public void addDebug(List<String> debug) {
        if (this.topNodeCount>this.idx2topNodeMapping.length/2) {
            debug.add("TLN#: " + this.topNodeCount);
        }
    }
}