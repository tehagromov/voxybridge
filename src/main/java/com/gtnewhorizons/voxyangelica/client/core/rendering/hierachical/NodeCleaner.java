package com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.AutoBindingShader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.DownloadStream;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.PrintfDebugUtil;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.UploadStream;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;

import static org.lwjgl.opengl.GL11.GL_FALSE;
import static org.lwjgl.opengl.GL30.glBindBufferBase;
import static org.lwjgl.opengl.GL30.glBindBufferRange;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BARRIER_BIT;
import static org.lwjgl.opengl.GL43.glDispatchCompute;

public class NodeCleaner {
    //TEMP diagnostic bypass for the sorter-link driver hang (see ctor).
    private static final boolean STUB_CLEANER_SHADERS = true;
    private static final int SORTING_WORKER_SIZE = 64;
    private static final int WORK_PER_THREAD = 8;
    static final int OUTPUT_COUNT = 256;


    private final AutoBindingShader sorter;
    private final AutoBindingShader resultTransformer;
    private final AutoBindingShader batchClear;


    final GlBuffer visibilityBuffer;
    private final GlBuffer outputBuffer;

    private final AsyncNodeManager nodeManager;
    int visibilityId = 0;


    public NodeCleaner(AsyncNodeManager nodeManager) {
        this.nodeManager = nodeManager;
        if (STUB_CLEANER_SHADERS) {
            //TEMP diagnostic: skip the cleaner compute programs (sorter link
            //hangs the driver on this machine). Buffers still exist because the
            //traverser binds visibilityBuffer; cleanup just never runs (leak).
            Logger.info("NodeCleaner: STUBBED, skipping shader compiles");
            this.sorter = null;
            this.resultTransformer = null;
            this.batchClear = null;
            this.outputBuffer = new GlBuffer(OUTPUT_COUNT*4+OUTPUT_COUNT*8);
            this.visibilityBuffer = new GlBuffer(nodeManager.maxNodeCount*4L).zero();
            this.visibilityBuffer.fill(-1);
            Logger.info("NodeCleaner: ready (stubbed)");
            return;
        }
        Logger.info("NodeCleaner: compiling sorter");
        this.sorter = Shader.makeAuto(PrintfDebugUtil.PRINTF_processor)
            .define("WORK_SIZE", SORTING_WORKER_SIZE)
            .define("ELEMS_PER_THREAD", WORK_PER_THREAD)
            .define("OUTPUT_SIZE", OUTPUT_COUNT)
            .define("VISIBILITY_BUFFER_BINDING", 1)
            .define("OUTPUT_BUFFER_BINDING", 2)
            .define("NODE_DATA_BINDING", 3)
            .add(ShaderType.COMPUTE, "voxy:lod/hierarchical/cleaner/sort_visibility.comp")
            .compile();
        Logger.info("NodeCleaner: compiling resultTransformer");
        this.resultTransformer = Shader.makeAuto()
            .define("OUTPUT_SIZE", OUTPUT_COUNT)
            .define("MIN_ID_BUFFER_BINDING", 0)
            .define("NODE_BUFFER_BINDING", 1)
            .define("OUTPUT_BUFFER_BINDING", 2)
            .define("VISIBILITY_BUFFER_BINDING", 3)
            .add(ShaderType.COMPUTE, "voxy:lod/hierarchical/cleaner/result_transformer.comp")
            .compile();
        Logger.info("NodeCleaner: compiling batchClear");
        this.batchClear = Shader.makeAuto()
            .define("VISIBILITY_BUFFER_BINDING", 0)
            .define("LIST_BUFFER_BINDING", 1)
            .add(ShaderType.COMPUTE, "voxy:lod/hierarchical/cleaner/batch_visibility_set.comp")
            .compile();
        Logger.info("NodeCleaner: allocating buffers");
        this.outputBuffer = new GlBuffer(OUTPUT_COUNT*4+OUTPUT_COUNT*8);
        this.visibilityBuffer = new GlBuffer(nodeManager.maxNodeCount*4L).zero();
        this.visibilityBuffer.fill(-1);
        Logger.info("NodeCleaner: ready");

        this.batchClear
                .ssbo("VISIBILITY_BUFFER_BINDING", this.visibilityBuffer);

        this.sorter
                .ssbo("VISIBILITY_BUFFER_BINDING", this.visibilityBuffer)
                .ssbo("OUTPUT_BUFFER_BINDING", this.outputBuffer);

    }


    public void tick(GlBuffer nodeDataBuffer) {
        this.visibilityId++;
        if (STUB_CLEANER_SHADERS) {
            return;
        }
        if (this.shouldCleanGeometry()) {
            this.outputBuffer.fill(this.nodeManager.maxNodeCount - 2);

            this.sorter.bind();
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, nodeDataBuffer.id);

            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            glDispatchCompute((this.nodeManager.getCurrentMaxNodeId() + (SORTING_WORKER_SIZE*WORK_PER_THREAD) - 1) / (SORTING_WORKER_SIZE*WORK_PER_THREAD), 1, 1);

            this.resultTransformer.bind();
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 0, this.outputBuffer.id, 0, 4 * OUTPUT_COUNT);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, nodeDataBuffer.id);
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 2, this.outputBuffer.id, 4 * OUTPUT_COUNT, 8 * OUTPUT_COUNT);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, this.visibilityBuffer.id);
            org.lwjgl.opengl.GL30.glUniform1ui(0, this.visibilityId);

            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            glDispatchCompute(1, 1, 1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);

            DownloadStream.INSTANCE.download(this.outputBuffer, 4 * OUTPUT_COUNT, 8 * OUTPUT_COUNT,
                    buffer -> this.nodeManager.submitRemoveBatch(buffer.copy())
            );
        }
    }

    private boolean shouldCleanGeometry() {
        long remaining = this.nodeManager.getGeometryCapacity() - this.nodeManager.getUsedGeometryCapacity();
        return remaining < 256_000_000;
    }

    public void updateIds(IntOpenHashSet collection) {
        if (STUB_CLEANER_SHADERS) {
            return;
        }
        if (!collection.isEmpty()) {
            int count = collection.size();
            long addr = UploadStream.INSTANCE.rawUploadAddress(count*4);

            long ptr = UploadStream.INSTANCE.getBaseAddress() + addr;
            var iter = collection.iterator();
            while (iter.hasNext()) {
                UnsafeUtil.memPutInt(ptr, iter.nextInt()); ptr+=4;
            }
            UploadStream.INSTANCE.commit();

            this.batchClear.bind();
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 1, UploadStream.INSTANCE.getRawBufferId(), addr, UploadStream.alignUpAlloc(count*4));
            org.lwjgl.opengl.GL30.glUniform1ui(0, count);
            org.lwjgl.opengl.GL30.glUniform1ui(1, this.visibilityId);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            glDispatchCompute((count+127)/128, 1, 1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        }
    }

    public void free() {
        if (this.sorter != null) {
            this.sorter.free();
        }
        this.visibilityBuffer.free();
        this.outputBuffer.free();
        if (this.batchClear != null) {
            this.batchClear.free();
        }
        if (this.resultTransformer != null) {
            this.resultTransformer.free();
        }
    }
}