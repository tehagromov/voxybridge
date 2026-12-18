package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.TimingStatistics;
import com.gtnewhorizons.voxyangelica.client.VoxyClient;
import com.gtnewhorizons.voxyangelica.client.config.VoxyConfig;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;
import com.gtnewhorizons.voxyangelica.client.core.model.ModelBakerySubsystem;
import com.gtnewhorizons.voxyangelica.client.core.rendering.RenderDistanceTracker;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.client.core.rendering.ViewportSelector;
import com.gtnewhorizons.voxyangelica.client.core.rendering.bounding.IBoundStore;
import com.gtnewhorizons.voxyangelica.client.core.rendering.bounding.StreamedBoundStore;
import com.gtnewhorizons.voxyangelica.client.core.rendering.building.RenderGenerationService;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.AsyncNodeManager;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.NodeCleaner;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.IUsesMeshlets;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.backend.AbstractSectionRenderer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.backend.mdic.MDICSectionRenderer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.geometry.BasicSectionGeometryData;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.geometry.IGeometryData;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.DownloadStream;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.FogParameters;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.PrintfDebugUtil;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.UploadStream;
import com.gtnewhorizons.voxyangelica.client.core.util.GPUTiming;
import com.gtnewhorizons.voxyangelica.client.core.util.IrisUtil;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.thread.ServiceManager;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import com.gtnewhorizons.voxyangelica.commonImpl.VoxyCommon;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

import java.util.Arrays;
import java.util.List;

//1.7.10 lift of the upstream render-system orchestrator. This owns the whole
//GPU-driven rendering stack for the engine of a single world: model bakery,
//render generation service, node manager/cleaner/traversal, the render
//pipeline and its section renderer, plus the per-frame viewport + renderOpaque
//calls. The MC-coupled integration layer (mixin) feeds it the vanilla
//projection/model-view matrices, fog and camera position every frame.
public class VoxyRenderSystem {
    //The render system of the currently active client world, set by the
    //integration layer (VoxyAngelica) and consumed by the per-frame renderer.
    public static volatile VoxyRenderSystem ACTIVE;

    private final WorldEngine worldIn;

    private final ModelBakerySubsystem modelService;
    private final RenderGenerationService renderGen;
    private final IGeometryData geometryData;
    private final AsyncNodeManager nodeManager;
    private final NodeCleaner nodeCleaner;
    private final HierarchicalOcclusionTraverser traversal;

    private final RenderDistanceTracker renderDistanceTracker;
    public final StreamedBoundStore visbleSectionStream;

    private final ViewportSelector<?> viewportSelector;

    private final AbstractRenderPipeline pipeline;
    private final RenderProperties properties;

    //1.7.10 has no sodium section rendering to disable and no shadow passes to
    //worry about, so the bounding-outline renderer of the upstream (frex-only
    //plus debug outlines) is not ported; the depth-bounding buffer is just
    //cleared every frame instead.

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static AbstractSectionRenderer.Factory<?, ? extends IGeometryData> getRenderBackendFactory() {
        return MDICSectionRenderer.FACTORY;
    }

    public VoxyRenderSystem(WorldEngine world, ServiceManager sm) {
        //Keep the world loaded, NOTE: this is done FIRST, to keep and ensure that even if the rest
        // of loading takes more than timeout, we keep the world acquired
        world.acquireRef();
        //Build marker so a running session can be matched to a specific jar.
        //(VoxyClient.initVoxyClient() is not called anywhere on this port, so the
        //marker used to live there logged nothing at all.)
        Logger.info("VOXYBUILDMARK depthCapture=preHandClear(glClear#1) depthDebugCmd=1 fadeDecoupled=1 crossLod=all depthWinFix=1 lightMeta=hi doublePlant=1 alphaCut=0.1 biomeLut=live ssao=depthNdcFix+defaultAuto doublePlantVariant=1 biomeGrad=1 irisDirect=1");
        //Apply the persisted LoD fog strength (voxy-config.json: lod_fog_strength).
        //The /voxymodels fogcap command tunes it live and writes it back, so this
        //is what makes a tuned value survive a restart.
        com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFogStrength = com.gtnewhorizons.voxyangelica.client.config.VoxyConfig.CONFIG.lodFogStrength;
        com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFadeWidth = com.gtnewhorizons.voxyangelica.client.config.VoxyConfig.CONFIG.lodFadeWidth;
        Logger.info("VOXYFOGSTRENGTH lodFogStrength=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFogStrength
                + " lodFadeWidth=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFadeWidth);
        Logger.info("Creating Voxy render system");

        System.gc();

        //wait for opengl to be finished, this should hopefully ensure all memory allocations are free
        GL11.glFinish();
        GL11.glFinish();

        this.worldIn = world;

        this.properties = RenderProperties.getRenderProperties();
        this.visbleSectionStream = new StreamedBoundStore();
        AbstractSectionRenderer.Factory<?, ? extends IGeometryData> backendFactory = getRenderBackendFactory();
        try {
            this.modelService = new com.gtnewhorizons.voxyangelica.client.core.model.ClientModelBakery(world.getMapper());
            this.renderGen = new RenderGenerationService(world, this.modelService, sm, IUsesMeshlets.class.isAssignableFrom(backendFactory.clz()));
            Logger.info("Stage 1: bakery + render generation service ready");

            this.geometryData = new BasicSectionGeometryData(1 << 20, 1L << 27);
            Logger.info("Stage 2: geometry data ready");

            this.nodeManager = new AsyncNodeManager(1 << 21, this.geometryData, this.renderGen);
            Logger.info("Stage 3: async node manager ready");
            this.nodeCleaner = new NodeCleaner(this.nodeManager);
            this.traversal = new HierarchicalOcclusionTraverser(this.nodeManager, this.nodeCleaner, this.renderGen);
            Logger.info("Stage 4: node cleaner + occlusion traverser ready");

            world.setDirtyCallback(this.nodeManager::worldEvent);

            Arrays.stream(world.getMapper().getBiomeEntries()).forEach(this.modelService::addBiome);
            world.getMapper().setBiomeCallback(this.modelService::addBiome);
            //Grow the bakery id table as the mapper registers states lazily;
            //otherwise mesh workers race the table growth (AIOOBE).
            if (this.modelService instanceof com.gtnewhorizons.voxyangelica.client.core.model.ClientModelBakery) {
                com.gtnewhorizons.voxyangelica.client.core.model.ClientModelBakery bakery =
                    (com.gtnewhorizons.voxyangelica.client.core.model.ClientModelBakery) this.modelService;
                world.getMapper().setStateCallback(entry -> bakery.ensureCapacity(entry.id));
            }
            Logger.info("Stage 5: world callbacks wired, biome entries registered");

            this.nodeManager.start();
            Logger.info("Stage 6: node manager started");
        } catch (RuntimeException e) {
            world.releaseRef();//If something goes wrong, we must release the world first
            throw e;
        }

        this.pipeline = RenderPipelineFactory.createPipeline(this.properties, this.nodeManager, this.nodeCleaner, this.traversal, () -> false);
        this.pipeline.setupExtraModelBakeryData(this.modelService);//Configure the model service
        Logger.info("Stage 7: render pipeline created");

        //Late stage traversal compile for shaders with taa
        this.traversal.lateStageCompile(this.pipeline);
        Logger.info("Stage 8: traversal shaders compiled");

        AbstractSectionRenderer<?, ?> sectionRenderer = backendFactory.create(this.pipeline, this.modelService.getStore(), this.geometryData);
        this.pipeline.setSectionRenderer(sectionRenderer);
        Logger.info("Stage 9: section renderer created");
        this.viewportSelector = new ViewportSelector<>(sectionRenderer::createViewport);
        Logger.info("Stage 10: viewport selector ready");

        {
            int minSec = 0;
            int maxSec = (256 >> 5) - 1;

            //Slightly cheeky stuff for MiB
            if (VoxyCommon.IS_MINE_IN_ABYSS) {//TODO: make this somehow configurable
                minSec = -8;
                maxSec = 7;
            }

            this.renderDistanceTracker = new RenderDistanceTracker(40,
                    minSec,
                    maxSec,
                    this.nodeManager::addTopLevel,
                    this.nodeManager::removeTopLevel);

            this.setRenderDistance(VoxyConfig.CONFIG.sectionRenderDistance);
        }

        Logger.info("Stage 11: render distance set (" + VoxyConfig.CONFIG.sectionRenderDistance + ")");
        Logger.info("Voxy render system created with " + this.geometryData.getMaxCapacity() + " geometry capacity, using pipeline '" + this.pipeline.getClass().getSimpleName() + "' with renderer '" + sectionRenderer.getClass().getSimpleName() + "'");
    }

    public Viewport<?> setupViewport(Matrix4fc vanillaProjection, Matrix4fc modelView, FogParameters fogParameters, int width, int height, double cameraX, double cameraY, double cameraZ) {
        return setupViewport0(vanillaProjection, modelView, fogParameters, width, height, cameraX, cameraY, cameraZ, this.properties.isZero2One());
    }

    //Iris direct mode: keep the standard OpenGL depth range so the LoD depth
    //matches the depth Iris wrote for the vanilla terrain.
    public Viewport<?> setupViewportIris(Matrix4fc vanillaProjection, Matrix4fc modelView, FogParameters fogParameters, int width, int height, double cameraX, double cameraY, double cameraZ) {
        return setupViewport0(vanillaProjection, modelView, fogParameters, width, height, cameraX, cameraY, cameraZ, false);
    }

    private Viewport<?> setupViewport0(Matrix4fc vanillaProjection, Matrix4fc modelView, FogParameters fogParameters, int width, int height, double cameraX, double cameraY, double cameraZ, boolean zeroToOne) {
        Viewport<?> viewport = this.getViewport();
        if (viewport == null) {
            return null;
        }

        //Do some very cheeky stuff for MiB
        if (VoxyCommon.IS_MINE_IN_ABYSS) {
            int sector = (((int) Math.floor(cameraX) >> 4) + 512) >> 10;
            cameraX -= sector << 14;//10+4
            cameraY += (16 + (256 - 32 - sector * 30)) * 16;
        }

        Matrix4f voxyProjection = computeProjectionMat(this.properties, vanillaProjection, zeroToOne);

        //1.7.10: no render rescaling is applied by the pipeline
        if (width == 0 || height == 0) {
            Logger.error("Viewport width or height was zero, this is bad bad bad");
            return null;
        }

        viewport
                .setVanillaProjection(vanillaProjection)
                .setProjection(voxyProjection)
                .setModelView(new Matrix4f(modelView))
                .setCamera(cameraX, cameraY, cameraZ)
                .setScreenSize(width, height)
                .setFogParameters(fogParameters)
                .update();

        if (VoxyClient.getOcclusionDebugState() == 0) {
            viewport.frameId++;
        }

        return viewport;
    }

    public void renderOpaque(Viewport<?> viewport, int sourceDepthTexture, int sourceColourTexture) {
        renderOpaque0(viewport, sourceDepthTexture, sourceColourTexture, false);
    }

    //Iris direct mode: draw LoD into the caller's currently bound framebuffer
    //(Iris gbuffer), sharing its depth buffer. No own composite.
    public void renderIris(Viewport<?> viewport) {
        renderOpaque0(viewport, 0, 0, true);
    }

    private void renderOpaque0(Viewport<?> viewport, int sourceDepthTexture, int sourceColourTexture, boolean irisDirect) {
        if (viewport == null) {
            return;
        }

        if (viewport.width <= 0 || viewport.height <= 0) {
            Logger.error("Viewport width or height was zero, this is bad bad bad, exiting frame");
            return;//Only render on valid viewport
        }

        if (!irisDirect && sourceDepthTexture == 0) {
            throw new IllegalStateException("Source depth texture cannot be 0");
        }

        if (!irisDirect) {
            dumpSourceDepth(sourceDepthTexture, viewport.width, viewport.height);
        }

        TimingStatistics.resetSamplers();

        TimingStatistics.all.start();
        GPUTiming.INSTANCE.marker();//Start marker
        TimingStatistics.main.start();

        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(this.properties.closerEqualDepthCompare());
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);

        //1.7.10 consumes no shader-storage bindings outside voxy, and the
        //pipeline fully re-binds what it needs every frame, so the upstream
        //save/restore of the ssbo slots (which needs an indexed gl getter that
        //lwjgl 2 does not expose) is omitted
        int oldFB = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);

        GL11.glViewport(0, 0, viewport.width, viewport.height);

        //In 1.7.10 the source depth texture has the same size as the viewport
        int scrWidth = viewport.width;
        int scrHeight = viewport.height;

        this.pipeline.preSetup(viewport);

        TimingStatistics.E.start();
        //No sodium section render to disable and no bounding-outline/debug
        //pass on 1.7.10: the depth-bounding buffer is only used for the chunk
        //occlusion mask, so just clear it
        viewport.depthBoundingBuffer.clear(this.properties.inverseClearDepth());
        TimingStatistics.E.stop();

        GPUTiming.INSTANCE.marker();
        if (irisDirect) {
            this.pipeline.setDirectFbo(oldFB);
        }
        //The entire rendering pipeline (excluding the chunkbound thing)
        this.pipeline.runPipeline(viewport, sourceDepthTexture, sourceColourTexture, scrWidth, scrHeight);
        if (irisDirect) {
            this.pipeline.setDirectFbo(0);
        }
        GPUTiming.INSTANCE.marker();

        TimingStatistics.main.stop();
        TimingStatistics.postDynamic.start();

        PrintfDebugUtil.tick();

        {
            //Tick upload stream (this is ok to do here as upload ticking is just memory management)
            UploadStream.INSTANCE.tick();

            this.renderDistanceTracker.setCenterAndProcess(viewport.cameraX, viewport.cameraZ);
            TimingStatistics.H.start();
            this.modelService.tick(900_000);
            TimingStatistics.H.stop();
        }

        TimingStatistics.postDynamic.stop();

        GPUTiming.INSTANCE.tick();

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, oldFB);
        GL11.glViewport(0, 0, viewport.width, viewport.height);

        {//Reset state manager stuffs
            GL20.glUseProgram(0);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);

            GL30.glBindVertexArray(0);//Clear binding

            for (int i = 0; i < 12; i++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
                GL33.glBindSampler(i, 0);
            }

IrisUtil.clearIrisSamplers();//Thanks iris (sigh)

        GL14.glBlendEquation(GL14.GL_FUNC_ADD);
        GL14.glBlendFuncSeparate(0, 0, 0, 0);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDepthFunc(GL11.GL_LESS);
        }

        TimingStatistics.all.stop();
    }

    public static float getVanillaRenderDistance() {
        return IBoundStore.getRenderDistanceBlocks();
    }

    //TEMP DIAG: dump how much of the source vanilla depth is "empty" (== 1.0)
    //vs has terrain. Correlates with VOXYCOLOUR coverage: if the source depth
    //is mostly empty but coverage is 0, the stencil mask pass wiped everything;
    //if the source depth itself is all-zero/garbage, the world never rendered
    //into the voxy bridge framebuffer.
    private long lastDepthLog;

    private void dumpSourceDepth(int tex, int w, int h) {
        if (!com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.diagReadbacks) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - this.lastDepthLog < 5000) {
            return;
        }
        this.lastDepthLog = now;
        if (tex <= 0 || w <= 0 || h <= 0) {
            return;
        }
        try {
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, tex);
            org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT, org.lwjgl.opengl.GL11.GL_UNSIGNED_INT, buf);
            long n = (long) w * h;
            //Bucket by ACTUAL view distance, not the raw normalized value. With
            //near 0.05 / far = RD*32 every terrain pixel past ~44 blocks sits in
            //[0.999,1.0], so the old empty/near split could not tell far terrain
            //from sky. sky == exactly the clear value (no fragment ever lands on
            //it); farT == real terrain beyond ~44 blocks that the tightened
            //stencil threshold must now classify as terrain.
            long sky = 0, farT = 0, near = 0, hand = 0;
            double sum = 0;
            for (long p = 0; p < n; p++) {
                int v = buf.getInt((int) (p * 4));
                //glGetTexImage converts the depth to the requested type over the
                //full type range, so a GL_UNSIGNED_INT read of a 24-bit depth
                //arrives scaled to 2^32-1 - NOT as a 24-bit value in the low
                //bits. Masking 0xFFFFFF therefore produced frac(256*d): sky still
                //read as exactly 1.0, but every terrain pixel aliased into a
                //sawtooth and the near/far buckets were meaningless. Shift the
                //top 24 bits down instead.
                float d = (v >>> 8) / 16777215.0f;
                sum += d;
                if (d >= 1.0f - 1.0e-6f) {
                    sky++;
                } else if (d >= 0.999f) {
                    farT++;
                } else if (d >= 0.9f) {
                    near++;
                } else {
                    hand++;
                }
            }
            Logger.info("VOXYDEPTH size=" + w + "x" + h
                    + " sky=" + (100.0 * sky / n)
                    + "% farT=" + (100.0 * farT / n)
                    + "% near=" + (100.0 * near / n)
                    + "% hand=" + (100.0 * hand / n)
                    + "% avg=" + String.format("%.4f", sum / n));
        } catch (Throwable t) {
            Logger.warn("VOXYDEPTH failed: " + t);
        }
    }

    //Reads the projection passed in by the integration layer (which is the
    //actual vanilla GL_PROJECTION matrix) and replaces its near/far planes with
    //the voxy ones. On 1.7.10 the input matrix already is the real camera
    //projection, so the extra projection captured from the game-renderer state
    //in the upstream is just identity and is omitted.
    private static Matrix4f computeProjectionMat(RenderProperties properties, Matrix4fc base, boolean zeroToOne) {
        float near = getVanillaRenderDistance() <= 32.0f ? 8f : 16f;
        float far = 16 * 3000;
        if (!zeroToOne) {
            //Iris direct mode writes into the same depth buffer as the vanilla
            //chunks: keep their near plane so nearby depths line up, only the
            //far plane is extended to cover the LoD range.
            try {
                float denomNear = base.m22() - 1.0f;
                float denomFar = base.m22() + 1.0f;
                if (Math.abs(denomNear) > 1e-6f) {
                    float n = base.m32() / denomNear;
                    if (n > 0.001f && n < far * 0.5f) {
                        near = n;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        //Flip near and far on reverse depth
        if (properties.isReverseZ()) {
            float tmp = near;
            near = far;
            far = tmp;
        }

        return new Matrix4f(base)
                .m22((zeroToOne ? far : (far + near)) / (near - far))
                .m32((zeroToOne ? far : (far + far)) * near / (near - far));
    }

    public void setRenderDistance(float renderDistance) {
        this.renderDistanceTracker.setRenderDistance((int) Math.ceil(renderDistance + 1));//the +1 is to cover the outer ring of chunks when rendering a circle
    }

    public Viewport<?> getViewport() {
        return this.viewportSelector.getViewport();
    }

    public ModelBakerySubsystem getModelService() {
        return this.modelService;
    }

    public void addDebugInfo(List<String> debug) {
        debug.add("Buf/Tex [#/Mb]: [" + GlBuffer.getCount() + "/" + (GlBuffer.getTotalSize() / 1_000_000) + "],[" + GlTexture.getCount() + "/" + (GlTexture.getEstimatedTotalSize() / 1_000_000) + "]");
        {
            this.modelService.addDebugData(debug);
            this.renderGen.addDebugData(debug);
            this.nodeManager.addDebug(debug);
            this.pipeline.addDebug(debug);
        }
        {
            TimingStatistics.update();
            debug.add("Voxy frame runtime (millis): " + TimingStatistics.dynamic.pVal() + ", " + TimingStatistics.main.pVal() + ", " + TimingStatistics.postDynamic.pVal() + ", " + TimingStatistics.all.pVal());
            debug.add("Extra time: " + TimingStatistics.A.pVal() + ", " + TimingStatistics.B.pVal() + ", " + TimingStatistics.C.pVal() + ", " + TimingStatistics.D.pVal());
            debug.add("Extra 2 time: " + TimingStatistics.E.pVal() + ", " + TimingStatistics.F.pVal() + ", " + TimingStatistics.G.pVal() + ", " + TimingStatistics.H.pVal() + ", " + TimingStatistics.I.pVal());
        }
        debug.add(GPUTiming.INSTANCE.getDebug());
        PrintfDebugUtil.addToOut(debug);
    }

    public void shutdown() {
        Logger.info("Flushing download stream");
        DownloadStream.INSTANCE.flushWaitClear();
        Logger.info("Shutting down rendering");
        try {
            //Cleanup callbacks
            this.worldIn.setDirtyCallback(null);
            this.worldIn.getMapper().setBiomeCallback(null);
            this.worldIn.getMapper().setStateCallback(null);

            this.nodeManager.stop();

            this.modelService.shutdown();
            this.renderGen.shutdown();
            this.traversal.free();
            this.nodeCleaner.free();
            this.geometryData.free();

            this.visbleSectionStream.free();

            this.viewportSelector.free();
        } catch (Exception e) {
            Logger.error("Error shutting down renderer components", e);
        }
        Logger.info("Shutting down render pipeline");
        try {
            this.pipeline.free();
        } catch (Exception e) {
            Logger.error("Error releasing render pipeline", e);
        }

        Logger.info("Flushing download stream");
        DownloadStream.INSTANCE.flushWaitClear();

        //Release hold on the world
        this.worldIn.releaseRef();
        Logger.info("Render shutdown completed");
    }

    public WorldEngine getEngine() {
        return this.worldIn;
    }
}