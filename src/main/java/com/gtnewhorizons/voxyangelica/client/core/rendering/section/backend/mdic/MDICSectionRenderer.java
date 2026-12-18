package com.gtnewhorizons.voxyangelica.client.core.rendering.section.backend.mdic;

import com.gtnewhorizons.voxyangelica.client.RenderStatistics;
import com.gtnewhorizons.voxyangelica.client.VoxyClient;
import com.gtnewhorizons.voxyangelica.client.config.VoxyConfig;
import com.gtnewhorizons.voxyangelica.client.core.AbstractRenderPipeline;
import com.gtnewhorizons.voxyangelica.client.core.gl.Capabilities;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlVertexArray;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderLoader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;
import com.gtnewhorizons.voxyangelica.client.core.model.ModelStore;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.backend.AbstractSectionRenderer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.geometry.BasicSectionGeometryData;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.DownloadStream;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.LightMapHelper;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.SharedIndexBuffer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.UploadStream;
import com.gtnewhorizons.voxyangelica.client.core.util.GPUTiming;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import com.gtnewhorizons.voxyangelica.commonImpl.VoxyCommon;
import org.joml.Matrix4f;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;

import java.util.List;

import static org.lwjgl.opengl.ARBIndirectParameters.GL_PARAMETER_BUFFER_ARB;
import static org.lwjgl.opengl.ARBIndirectParameters.glMultiDrawElementsIndirectCountARB;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.glBlendFuncSeparate;
import static org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL30.glBindBufferBase;
import static org.lwjgl.opengl.GL30.glBindVertexArray;
import static org.lwjgl.opengl.GL31.GL_UNIFORM_BUFFER;
import static org.lwjgl.opengl.GL32.GL_FIRST_VERTEX_CONVENTION;
import static org.lwjgl.opengl.GL32.glProvokingVertex;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL40.GL_DRAW_INDIRECT_BUFFER;
import static org.lwjgl.opengl.GL40.glDrawElementsIndirect;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;
import static org.lwjgl.opengl.GL42.GL_COMMAND_BARRIER_BIT;
import static org.lwjgl.opengl.GL43.GL_DISPATCH_INDIRECT_BUFFER;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BUFFER;
import static org.lwjgl.opengl.GL43.GL_SHADER_STORAGE_BARRIER_BIT;

//Uses MDIC to render the sections
public class MDICSectionRenderer extends AbstractSectionRenderer<MDICViewport, BasicSectionGeometryData> {
    public static final Factory<MDICViewport, BasicSectionGeometryData> FACTORY = AbstractSectionRenderer.Factory.create(MDICSectionRenderer.class);

    public static final int OPAQUE_DRAW_COUNT = 400_000;
    public static final int TRANSLUCENT_DRAW_COUNT = 100_000;
    public static final int TEMPORAL_DRAW_COUNT = 100_000;
    private static final int TRANSLUCENT_OFFSET = OPAQUE_DRAW_COUNT;
    private static final int TEMPORAL_OFFSET = TRANSLUCENT_OFFSET+TRANSLUCENT_DRAW_COUNT;
    private static final int STATISTICS_BUFFER_BINDING = 8;
    private long lastCmdCountLog;
    private long lastGeomDump;
    private long lastBuildDump;
    //Watchdog: consecutive throttled samples with zero draws while geometry is
    //loaded (draws==0 with a living world is never legitimate). Fires a
    //transient reset that reuses the normal resize realloc paths.
    private static int zeroDrawStreak;
    private static long lastWatchdogFire;

    //TEMP DIAG: after the prep pass, dump what the cull pass is about to consume:
    //the drawCountCallBuffer counters + the cull indirect command (index 1, byte 24)
    //and the render-list section count written by the traversal. If sectionCount is
    //non-zero but the draws end up 0 (visible sections), the cull's depth visibility
    //is the failure point; if sectionCount itself is 0, the traversal->prep link broke.
    private void dumpBuildState(MDICViewport viewport) {
        long now = System.currentTimeMillis();
        if (now - lastBuildDump < 5000) return;
        lastBuildDump = now;
        try {
            int DRAW = 0x8C8D;//GL_COPY_READ_BUFFER
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, viewport.drawCountCallBuffer.id);
            java.nio.ByteBuffer cm = org.lwjgl.BufferUtils.createByteBuffer(4 * 12);
            org.lwjgl.opengl.GL15.glGetBufferSubData(DRAW, 0, cm);
            int dispX = cm.getInt(0), dispY = cm.getInt(4), dispZ = cm.getInt(8);
            int opaque = cm.getInt(12), transl = cm.getInt(16), temporal = cm.getInt(20);
            int cCount = cm.getInt(24), cInst = cm.getInt(28), cFirstIdx = cm.getInt(32);
            int cBaseV = cm.getInt(36), cBaseInst = cm.getInt(40);

            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, viewport.indirectLookupBuffer.id);
            java.nio.ByteBuffer rl = org.lwjgl.BufferUtils.createByteBuffer(4 * 8);
            org.lwjgl.opengl.GL15.glGetBufferSubData(DRAW, 0, rl);
            int sectionCount = rl.getInt(0);
            int s0 = rl.getInt(4), s1 = rl.getInt(8), s2 = rl.getInt(12), s3 = rl.getInt(16);
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, 0);

            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYBUILD disp=" + dispX + "," + dispY + "," + dispZ
                    + " opaque=" + opaque + " transl=" + transl + " temporal=" + temporal
                    + " cullcmd[c=" + cCount + ",i=" + cInst + ",fi=" + cFirstIdx + ",bv=" + cBaseV + ",bi=" + cBaseInst + "]"
                    + " rlCount=" + sectionCount + " rl0..3=" + s0 + "," + s1 + "," + s2 + "," + s3
                    + " viewport=" + viewport.width + "x" + viewport.height
                    + " cam=" + String.format("%.1f,%.1f,%.1f", viewport.cameraX, viewport.cameraY, viewport.cameraZ)
                    + " section=" + viewport.section + " frameId=" + viewport.frameId
                    + " hiz=0x" + Integer.toHexString(viewport.hiZBuffer.getPackedLevels()));
        } catch (Throwable t) {
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYBUILD failed: " + t);
        }
    }

    //TEMP DIAG: decode the head of the indirect command stream + the geometry
    //it references, to see where the draw actually points.
    private void dumpGeometryStart(MDICViewport viewport) {
        try {
            int DRAW = 0x8C8D;//GL_COPY_READ_BUFFER
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, viewport.drawCallBuffer.id);
            java.nio.ByteBuffer cm = org.lwjgl.BufferUtils.createByteBuffer(4 * 20);
            org.lwjgl.opengl.GL15.glGetBufferSubData(DRAW, 0, cm);
            StringBuilder sb = new StringBuilder("VOXYCMD");
            int[] baseInstance = new int[4];
            for (int i = 0; i < 4; i++) {
                int count = cm.getInt(i * 20);
                int inst = cm.getInt(i * 20 + 4);
                int firstIndex = cm.getInt(i * 20 + 8);
                int baseVertex = cm.getInt(i * 20 + 12);
                int baseInstance2 = cm.getInt(i * 20 + 16);
                baseInstance[i] = baseInstance2;
                sb.append(" [").append(count).append(",").append(inst).append(",").append(firstIndex)
                        .append(",").append(baseVertex).append(",").append(baseInstance2).append("]");
            }
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, 0);

            java.nio.ByteBuffer pos = org.lwjgl.BufferUtils.createByteBuffer(8 * 4);
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, viewport.positionScratchBuffer.id);
            org.lwjgl.opengl.GL15.glGetBufferSubData(DRAW, 0, pos);
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, 0);
            for (int i = 0; i < 4; i++) {
                int lo = pos.getInt(i * 8);
                int hi = pos.getInt(i * 8 + 4);
                int lod = lo >>> 28;
                int yy = ((lo << 4) ) >> 24;
                int xx = ((hi << 4) ) >> 8;
                int zz = ((lo & 0xFFFFF) << 4) | (hi >>> 28);
                zz = (zz << 8) >> 8;
                sb.append(" |sec").append(i).append(" base").append(baseInstance[i])
                        .append(" lo=0x").append(Integer.toHexString(lo))
                        .append(" hi=0x").append(Integer.toHexString(hi))
                        .append(" pos=").append(xx).append(",").append(yy).append(",").append(zz)
                        .append(" lod=").append(lod);
            }

            //Decode the first quad referenced by the first command
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, this.geometryManager.getGeometryBuffer().id);
            int quadOff = cm.getInt(12) >> 2;
            java.nio.ByteBuffer q = org.lwjgl.BufferUtils.createByteBuffer(8);
            org.lwjgl.opengl.GL15.glGetBufferSubData(DRAW, (long) quadOff * 8L, q);
            org.lwjgl.opengl.GL15.glBindBuffer(DRAW, 0);
            int qlo = q.getInt(0);
            int qhi = q.getInt(4);
            int qx = (qlo >>> 21) & 0x1F;
            int qy = (qlo >>> 16) & 0x1F;
            int qz = (qlo >>> 11) & 0x1F;
            int qface = qlo & 7;
            int qsx = ((qlo >>> 3) & 0xF) + 1;
            int qsy = ((qlo >>> 7) & 0xF) + 1;
            int qstate = (qlo >>> 26) & 0x3F;
            if (qhi != 0) {
                qstate |= (qhi & 0x3FFF) << 6;
            }
            sb.append(" |quad lo=0x").append(Integer.toHexString(qlo))
                    .append(" hi=0x").append(Integer.toHexString(qhi))
                    .append(" off=").append(quadOff)
                    .append(" pos=").append(qx).append(",").append(qy).append(",").append(qz)
                    .append(" face=").append(qface).append(" size=").append(qsx).append("x").append(qsy)
                    .append(" state=").append(qstate);
            //Light byte lives at quad bits 55-62 (low nibble sky, high nibble
            //block): daylight surface must read sky=15. Zeros here mean the
            //voxel light never made it into the mesh (dark LoD).
            long quad64 = (Integer.toUnsignedLong(qhi) << 32) | Integer.toUnsignedLong(qlo);
            int light = (int) ((quad64 >>> 55) & 0xFF);
            sb.append(" light=0x").append(Integer.toHexString(light))
                    .append(" (sky=").append(light & 0xF).append(" block=").append((light >> 4) & 0xF).append(")");
            com.gtnewhorizons.voxyangelica.common.Logger.info(sb.toString());
        } catch (Throwable t) {
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYCMD diag failed: " + t);
        }
    }

    //TEMP DIAG: coverage of the opaque pass right after the MultiDraw, before
    //anything else touches the pipeline framebuffer.
    private long lastOpaqueDump;

    private void dumpOpaqueCoverage(MDICViewport viewport) {
        long now = System.currentTimeMillis();
        if (now - lastOpaqueDump < 5000) {
            return;
        }
        lastOpaqueDump = now;
        int w = viewport.width;
        int h = viewport.height;
        if (w <= 0 || h <= 0) {
            return;
        }
        try {
            org.lwjgl.opengl.GL11.glFinish();
            org.lwjgl.opengl.GL11.glReadBuffer(org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0);
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, w, h, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            long n = (long) w * h;
            long covered = 0;
            long minx = w, maxx = 0, miny = h, maxy = 0;
            double sr = 0, sg = 0, sb = 0;
            for (long p = 0; p < n; p++) {
                int base = (int) p * 4;
                int a = buf.get(base + 3) & 0xFF;
                if (a > 0) {
                    covered++;
                    int x = (int) (p % w);
                    int y = (int) (p / w);
                    if (x < minx) minx = x;
                    if (x > maxx) maxx = x;
                    if (y < miny) miny = y;
                    if (y > maxy) maxy = y;
                    sr += buf.get(base) & 0xFF;
                    sg += buf.get(base + 1) & 0xFF;
                    sb += buf.get(base + 2) & 0xFF;
                }
            }
            com.gtnewhorizons.voxyangelica.common.Logger.info(
                    "VOXYOPAQUE cov=" + String.format("%.4f", 100.0 * covered / n) + "% px=" + covered
                            + " bbox=(" + minx + "," + miny + ")-(" + maxx + "," + maxy + ")"
                            + (covered > 0 ? " avg0x" + String.format("%02x%02x%02x",
                            (int) (sr / covered), (int) (sg / covered), (int) (sb / covered)) : ""));
        } catch (Throwable t) {
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYOPAQUE failed: " + t);
        }
    }

    private final Shader terrainShader;
    private final Shader translucentTerrainShader;

    private final Shader commandGenShader = Shader.make()
            .define("TRANSLUCENT_WRITE_BASE", 1024)
            .define("TEMPORAL_OFFSET", TEMPORAL_OFFSET)

            .define("TRANSLUCENT_DISTANCE_BUFFER_BINDING", 7)

            .defineIf("HAS_STATISTICS", RenderStatistics.enabled)
            .defineIf("STATISTICS_BUFFER_BINDING", RenderStatistics.enabled, STATISTICS_BUFFER_BINDING)

            .add(ShaderType.COMPUTE, "voxy:lod/gl46/cmdgen.comp")
            .compile();

    private final Shader prepShader = Shader.make()
            .add(ShaderType.COMPUTE, "voxy:lod/gl46/prep.comp")
            .compile();

    private final Shader cullShader;

    private final Shader prefixSumShader = Shader.make()
            .add(ShaderType.COMPUTE, Capabilities.INSTANCE.subgroup?"voxy:util/prefixsum/inital3.comp":"voxy:util/prefixsum/simple.comp")
            .define("IO_BUFFER", 0)
            .compile();

    private final Shader translucentGenShader = Shader.make()
            .add(ShaderType.COMPUTE, "voxy:lod/gl46/buildtranslucents.comp")
            .define("TRANSLUCENT_WRITE_BASE", 1024)
            .define("TRANSLUCENT_DISTANCE_BUFFER_BINDING", 5)
            .define("TRANSLUCENT_OFFSET", TRANSLUCENT_OFFSET)

            .compile();

    private final GlBuffer uniform = new GlBuffer(1024).zero();
    private final GlBuffer distanceCountBuffer = new GlBuffer(1024*4+TRANSLUCENT_DRAW_COUNT*4).zero();
    private final GlBuffer statisticsBuffer = new GlBuffer(1024).zero();

    private final AbstractRenderPipeline pipeline;
    public MDICSectionRenderer(AbstractRenderPipeline pipeline, ModelStore modelStore, BasicSectionGeometryData geometryData) {
        super(pipeline.properties, modelStore, geometryData);
        this.pipeline = pipeline;

        String vertex = ShaderLoader.parse("voxy:lod/gl46/quads3.vert");
        String taa = pipeline.taaFunction("taaShift");
        if (taa != null) {
            vertex += "\n"+taa;
        }
        var builder = Shader.make()
                .apply(this.properties::apply)
                .defineIf("TAA_PATCH", taa != null)
                .defineIf("DEBUG_RENDER", false)
                //Tunable from voxy-config.json (lod_brightness) so the albedo lift
                //can be dialled without a rebuild; quads.frag only supplies a
                //fallback under #ifndef.
                .define("LOD_BRIGHTNESS", VoxyConfig.CONFIG.lodBrightness)

                .addSource(ShaderType.VERTEX, vertex);

        addDirectionalFaceTint(builder, null);

        String frag = ShaderLoader.parse("voxy:lod/gl46/quads.frag");

        String opaqueFrag = pipeline.patchOpaqueShader(this, frag);
        opaqueFrag = opaqueFrag==null?frag:opaqueFrag;

        this.terrainShader = tryCompilePatchedOrNormal(builder, opaqueFrag, frag);

        String translucentFrag = pipeline.patchTranslucentShader(this, frag);
        translucentFrag = translucentFrag==null?frag:translucentFrag;

        this.translucentTerrainShader = tryCompilePatchedOrNormal(builder.define("TRANSLUCENT"), translucentFrag, frag);

        if (this.pipeline.hasTAA()) {
            this.cullShader = Shader.make()
                    .apply(this.properties::apply)
                    .addSource(ShaderType.VERTEX, ShaderLoader.parse("voxy:lod/gl46/cull/raster.vert")+"\n\n\n\n"+pipeline.taaFunction("getTAA"))
                    .define("TAA")
                    .add(ShaderType.FRAGMENT, "voxy:lod/gl46/cull/raster.frag")
                    .compile();
        } else {
            this.cullShader = Shader.make()
                    .apply(this.properties::apply)
                    .add(ShaderType.VERTEX, "voxy:lod/gl46/cull/raster.vert")
                    .add(ShaderType.FRAGMENT, "voxy:lod/gl46/cull/raster.frag")
                    .compile();
        }
    }

    private void uploadUniformBuffer(MDICViewport viewport) {
        long ptr = UploadStream.INSTANCE.upload(this.uniform, 0, 1024);

        var mat = new Matrix4f(viewport.MVP);
        mat.translate(-viewport.innerTranslation.x, -viewport.innerTranslation.y, -viewport.innerTranslation.z);
        mat.getToAddress(ptr); ptr += 4*4*4;

        viewport.section.getToAddress(ptr); ptr += 4*3;

        if (viewport.frameId<0) {
            Logger.error("Frame ID negative, this will cause things to break, wrapping around");
            viewport.frameId &= 0x7fffffff;
        }
        UnsafeUtil.memPutInt(ptr, viewport.frameId&0x7fffffff); ptr += 4;
        viewport.innerTranslation.getToAddress(ptr); ptr += 4*3;

        //std140 puts the next vec4 at byte 96 (4 bytes padding after vec3).
        //Biome colour map: origin relative to the base section, 1/span, ready.
        com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.update(viewport.cameraX, viewport.cameraZ);
        long biomePtr = ptr + 4;
        UnsafeUtil.memPutFloat(biomePtr, (float) (com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.getOriginX() - viewport.section.x * 32));
        UnsafeUtil.memPutFloat(biomePtr + 4, (float) (com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.getOriginZ() - viewport.section.z * 32));
        UnsafeUtil.memPutFloat(biomePtr + 8, 1.0f / com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.SPAN);
        UnsafeUtil.memPutFloat(biomePtr + 12, com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.isReady() ? 1.0f : 0.0f);

        UploadStream.INSTANCE.commit();
    }


    private void bindRenderingBuffers(MDICViewport viewport) {
        glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, this.geometryManager.getGeometryBuffer().id);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, this.geometryManager.getMetadataBuffer().id);
        this.modelStore.bind(3, 4, 0);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 5, viewport.positionScratchBuffer.id);
        LightMapHelper.bind(1);
        com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.bind(5);
        // glBindTextureUnit not in LWJGL2 - use state-based
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + 2);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, viewport.depthBoundingBuffer.getDepthTex().id);

        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, SharedIndexBuffer.INSTANCE.id());
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, viewport.drawCallBuffer.id);
        glBindBuffer(GL_PARAMETER_BUFFER_ARB, viewport.drawCountCallBuffer.id);
    }

    private void renderTerrain(MDICViewport viewport, long indirectOffset, long drawCountOffset, int maxDrawCount) {
        glDisable(GL_CULL_FACE);
        glDisable(GL_BLEND);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(this.properties.closerEqualDepthCompare());
        this.terrainShader.bind();
        glBindVertexArray(GlVertexArray.STATIC_VAO);
        this.pipeline.setupAndBindOpaque(viewport);
        this.bindRenderingBuffers(viewport);

        glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        glProvokingVertex(GL_FIRST_VERTEX_CONVENTION);

        //TEMP DIAG: throttled readback of the opaque draw count (offset 4*3)
        //that this very draw will use. If it is 0, glMultiDraw... draws nothing
        //and the huge cmd0 in the stats is dead weight.
        long now = System.currentTimeMillis();
        if (now - lastCmdCountLog > 2000) {
            lastCmdCountLog = now;
            try {
                java.nio.ByteBuffer cnt = org.lwjgl.BufferUtils.createByteBuffer(4);
                org.lwjgl.opengl.GL15.glGetBufferSubData(org.lwjgl.opengl.ARBIndirectParameters.GL_PARAMETER_BUFFER_ARB, 4 * 3, cnt);
                int n = cnt.getInt(0);
                com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYCMDC opaqueDraws=" + n);
                if (n == 0) {
                    //Stuck-cull forensics: frustum/MVP/projection when traversal
                    //produces draws for living topNodes but cull emits nothing.
                    //Resize ping-pong corrupts the captured projection aspect.
                    StringBuilder planes = new StringBuilder();
                    for (int i = 0; i < 6; i++) {
                        var pl = viewport.frustumPlanes[i];
                        planes.append(" [").append(String.format("%.3f,%.3f,%.3f,%.3f", pl.x, pl.y, pl.z, pl.w)).append("]");
                    }
                    com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYFRUSTUM draws=0"
                            + " viewport=" + viewport.width + "x" + viewport.height
                            + " cam=" + String.format("%.1f,%.1f,%.1f", viewport.cameraX, viewport.cameraY, viewport.cameraZ)
                            + " section=" + viewport.section + " frameId=" + viewport.frameId
                            + " proj[m00=" + String.format("%.4f", viewport.projection.m00())
                            + ",m11=" + String.format("%.4f", viewport.projection.m11())
                            + ",m22=" + String.format("%.4f", viewport.projection.m22())
                            + ",m32=" + String.format("%.4f", viewport.projection.m32()) + "]"
                            + " vanillaProj[m00=" + String.format("%.4f", viewport.vanillaProjection.m00())
                            + ",m11=" + String.format("%.4f", viewport.vanillaProjection.m11()) + "]"
                            + " hiz=0x" + Integer.toHexString(viewport.hiZBuffer.getPackedLevels())
                            + " planes=" + planes);
                    int err;
                    StringBuilder errs = new StringBuilder();
                    while ((err = org.lwjgl.opengl.GL11.glGetError()) != org.lwjgl.opengl.GL11.GL_NO_ERROR) {
                        errs.append("0x").append(Integer.toHexString(err)).append(" ");
                    }
                    if (errs.length() > 0) {
                        com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYGLERR after zero-draw: " + errs);
                    }
                }
                //Watchdog: zero draws with loaded geometry is never legitimate
                //(fully-masked frames still emit draws; fragments die, not the
                //commands). Three consecutive throttled zeroes (~6s) fire a
                //transient reset through the normal resize realloc paths.
                long sections = this.geometryManager.getSectionCount();
                if (n == 0 && sections > 50) {
                    zeroDrawStreak++;
                    if (zeroDrawStreak >= 3 && now - lastWatchdogFire > 10000) {
                        lastWatchdogFire = now;
                        zeroDrawStreak = 0;
                        try {
                            //Arm only: applied at next frame start (setup/update).
                            //Direct frees here would yank targets out from under
                            //this very frame (SSAO NPE / unbound draws).
                            viewport.transientResetArmed = true;
                            this.pipeline.invalidateTransient();
                            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYWATCHDOG fired: draws=0 x3 with sections=" + sections
                                    + " viewport=" + viewport.width + "x" + viewport.height
                                    + " frameId=" + viewport.frameId + " (transient reset)");
                        } catch (Throwable t) {
                            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYWATCHDOG failed: " + t);
                        }
                    } else {
                        com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYWATCHDOG streak=" + zeroDrawStreak + " sections=" + sections);
                    }
                } else {
                    if (zeroDrawStreak > 0) {
                        com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYWATCHDOG recovered: draws=" + n + " sections=" + sections);
                    }
                    zeroDrawStreak = 0;
                }
            } catch (Throwable t) {
                com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYCMDC failed: " + t);
            }
        }

        if (VoxyClient.getOcclusionDebugState()==3) {
            glPolygonMode(GL_FRONT_AND_BACK, GL_LINE);
        }
        glMultiDrawElementsIndirectCountARB(GL_TRIANGLES, GL_UNSIGNED_SHORT, indirectOffset, drawCountOffset, maxDrawCount, 0);
        if (VoxyClient.getOcclusionDebugState()==3) {
            glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
        }

        long now2 = System.currentTimeMillis();
        if (now2 - lastGeomDump > 5000) {
            lastGeomDump = now2;
            dumpGeometryStart(viewport);
        }

        glEnable(GL_CULL_FACE);
        glBindVertexArray(0);
        glBindSampler(0, 0);
        com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.unbind(5);
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + 0);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
        glBindSampler(1, 0);
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + 1);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
    }

    @Override
    public void renderOpaque(MDICViewport viewport) {
        if (this.geometryManager.getSectionCount() == 0) return;

        this.uploadUniformBuffer(viewport);

        this.pipeline.clearLodColour();

        this.renderTerrain(viewport, 0, 4*3, Math.min((int)(this.geometryManager.getSectionCount()*4.4+128), OPAQUE_DRAW_COUNT));
        this.dumpOpaqueCoverage(viewport);
    }

    @Override
    public void renderTranslucent(MDICViewport viewport) {
        if (this.geometryManager.getSectionCount() == 0) return;

        glEnable(GL_BLEND);
        glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

        glDisable(GL_CULL_FACE);
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(this.properties.closerEqualDepthCompare());
        this.translucentTerrainShader.bind();
        glBindVertexArray(GlVertexArray.STATIC_VAO);
        this.pipeline.setupAndBindTranslucent(viewport);
        this.bindRenderingBuffers(viewport);

        glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        glProvokingVertex(GL_FIRST_VERTEX_CONVENTION);
        glMultiDrawElementsIndirectCountARB(GL_TRIANGLES, GL_UNSIGNED_SHORT, TRANSLUCENT_OFFSET*5*4, 4*4, Math.min(this.geometryManager.getSectionCount(), TRANSLUCENT_DRAW_COUNT), 0);

        glEnable(GL_CULL_FACE);
        glBindVertexArray(0);
        glBindSampler(0, 0);
        com.gtnewhorizons.voxyangelica.client.core.rendering.util.BiomeColourMap.unbind(5);
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + 0);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
        glBindSampler(1, 0);
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + 1);
        org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);

        glDisable(GL_BLEND);
    }

    @Override
    public void buildDrawCalls(MDICViewport viewport) {
        if (this.geometryManager.getSectionCount() == 0) return;
        this.uploadUniformBuffer(viewport);

        {
            this.prepShader.bind();
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, viewport.drawCountCallBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.getRenderList().id);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            org.lwjgl.opengl.GL43.glDispatchCompute(1,1,1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            this.dumpBuildState(viewport);
        }

        GPUTiming.INSTANCE.marker("OT");
        {
            this.cullShader.bind();
            if (this.pipeline.hasTAA()) this.pipeline.bindUniforms();
            glBindVertexArray(GlVertexArray.STATIC_VAO);
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, this.geometryManager.getMetadataBuffer().id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.visibilityBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, viewport.indirectLookupBuffer.id);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER, viewport.drawCountCallBuffer.id);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, SharedIndexBuffer.INSTANCE.id());
            glEnable(GL_DEPTH_TEST);
            glDepthFunc(this.properties.closerEqualDepthCompare());
            glColorMask(false, false, false, false);
            glDepthMask(false);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_COMMAND_BARRIER_BIT);
            org.lwjgl.opengl.GL40.glDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_BYTE, 6*4);
            glDepthMask(true);
            glColorMask(true, true, true, true);
            glDisable(GL_DEPTH_TEST);
            //NVRepresentativeFragmentTest is not available in LWJGL2
        }

        GPUTiming.INSTANCE.marker("CG");

        {
            this.distanceCountBuffer.zeroRange(0, 1024*4);
            this.commandGenShader.bind();
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, viewport.drawCallBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.drawCountCallBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, this.geometryManager.getMetadataBuffer().id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 4, viewport.visibilityBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 5, viewport.indirectLookupBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 6, viewport.positionScratchBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 7, this.distanceCountBuffer.id);

            if (RenderStatistics.enabled) {
                this.statisticsBuffer.zero();
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER, STATISTICS_BUFFER_BINDING, this.statisticsBuffer.id);
            }

            glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, viewport.drawCountCallBuffer.id);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            org.lwjgl.opengl.GL43.glDispatchComputeIndirect(0);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);

            if (RenderStatistics.enabled) {
                DownloadStream.INSTANCE.download(this.statisticsBuffer, down->{
                    final int LAYERS = WorldEngine.MAX_LOD_LAYER+1;
                    for (int i = 0; i < LAYERS; i++) {
                        RenderStatistics.visibleSections[i] = UnsafeUtil.memGetInt(down.address+i*4L);
                    }

                    for (int i = 0; i < LAYERS; i++) {
                        RenderStatistics.quadCount[i] = UnsafeUtil.memGetInt(down.address+LAYERS*4L+i*4L);
                    }
                });
            }
        }

        GPUTiming.INSTANCE.marker("TS");
        {
            this.prefixSumShader.bind();
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, this.distanceCountBuffer.id);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
            org.lwjgl.opengl.GL43.glDispatchCompute(1,1,1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);

            this.translucentGenShader.bind();
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, this.uniform.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, viewport.drawCallBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, viewport.drawCountCallBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, this.geometryManager.getMetadataBuffer().id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 4, viewport.indirectLookupBuffer.id);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 5, this.distanceCountBuffer.id);

            glBindBuffer(GL_DISPATCH_INDIRECT_BUFFER, viewport.drawCountCallBuffer.id);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT|org.lwjgl.opengl.GL42.GL_UNIFORM_BARRIER_BIT);
            org.lwjgl.opengl.GL43.glDispatchComputeIndirect(0);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        }

    }

    @Override
    public void renderTemporal(MDICViewport viewport) {
        if (this.geometryManager.getSectionCount() == 0) return;
        this.renderTerrain(viewport, TEMPORAL_OFFSET*5*4, 4*5, Math.min(this.geometryManager.getSectionCount(), TEMPORAL_DRAW_COUNT));
    }

    @Override
    public void addDebug(List<String> lines) {
        super.addDebug(lines);
    }

    @Override
    public MDICViewport createViewport() {
        return new MDICViewport(this.properties, this.geometryManager.getMaxSectionCount());
    }

    @Override
    public void free() {
        this.uniform.free();
        this.distanceCountBuffer.free();
        this.translucentTerrainShader.free();
        this.terrainShader.free();
        this.commandGenShader.free();
        this.cullShader.free();
        this.prepShader.free();
        this.translucentGenShader.free();
        this.prefixSumShader.free();
        this.statisticsBuffer.free();
    }
}