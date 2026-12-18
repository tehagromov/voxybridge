package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.RenderStatistics;
import com.gtnewhorizons.voxyangelica.client.TimingStatistics;
import com.gtnewhorizons.voxyangelica.client.VoxyClient;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlFramebuffer;
import com.gtnewhorizons.voxyangelica.client.core.model.ModelBakerySubsystem;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.AsyncNodeManager;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.NodeCleaner;
import com.gtnewhorizons.voxyangelica.client.core.rendering.post.FullscreenBlit;
import com.gtnewhorizons.voxyangelica.client.core.rendering.section.backend.AbstractSectionRenderer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.DepthFramebuffer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.DownloadStream;
import com.gtnewhorizons.voxyangelica.client.core.util.GPUTiming;
import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.lwjgl.opengl.GL11.GL_ALWAYS;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11.GL_EQUAL;
import static org.lwjgl.opengl.GL11.GL_KEEP;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_REPLACE;
import static org.lwjgl.opengl.GL11.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11.glBindTexture;
import static org.lwjgl.opengl.GL11.glColorMask;
import static org.lwjgl.opengl.GL11.glDepthFunc;
import static org.lwjgl.opengl.GL11.glDepthMask;
import static org.lwjgl.opengl.GL11.glDisable;
import static org.lwjgl.opengl.GL11.glEnable;
import static org.lwjgl.opengl.GL11.glStencilFunc;
import static org.lwjgl.opengl.GL11.glStencilMask;
import static org.lwjgl.opengl.GL11.glStencilOp;
import static org.lwjgl.opengl.GL11.glTexParameteri;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.glActiveTexture;
import static org.lwjgl.opengl.GL20.glUniform2f;
import static org.lwjgl.opengl.GL20.glUniformMatrix4;
import static org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL30.GL_DEPTH_ATTACHMENT;
import static org.lwjgl.opengl.GL30.GL_DEPTH_STENCIL;
import static org.lwjgl.opengl.GL30.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30.glBindFramebuffer;
import static org.lwjgl.opengl.GL30.glClearBufferfi;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glDeleteSamplers;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33.glSamplerParameteri;
import static org.lwjgl.opengl.GL42.GL_FRAMEBUFFER_BARRIER_BIT;
import static org.lwjgl.opengl.GL42.GL_PIXEL_BUFFER_BARRIER_BIT;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;

public abstract class AbstractRenderPipeline extends TrackedObject {
    public final RenderProperties properties;
    private final BooleanSupplier frexStillHasWork;

    private final AsyncNodeManager nodeManager;
    private final NodeCleaner nodeCleaner;
    private final HierarchicalOcclusionTraverser traversal;

    protected AbstractSectionRenderer<?,?> sectionRenderer;

    private final FullscreenBlit depthStencilSetup;

    public final DepthFramebuffer fb = new DepthFramebuffer(GL_DEPTH24_STENCIL8);

    private final GlFramebuffer scratchFramebuffer = new GlFramebuffer();

    protected final boolean deferTranslucency;

    //Iris direct mode: draw the LoD straight into an external framebuffer
    //(Iris gbuffer) instead of the pipeline's own target.
    protected boolean directOpaquePhase;

    public void setDirectFbo(int fbo) {
    }

    protected boolean isDirectMode() {
        return false;
    }

    private static final int DEPTH_SAMPLER = glGenSamplers();
    private static final FloatBuffer SCRATCH_FLOAT = BufferUtils.createFloatBuffer(4 * 4);
    private static long lastStencilScaleLog;
    static {
        glSamplerParameteri(DEPTH_SAMPLER, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(DEPTH_SAMPLER, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    }

    protected AbstractRenderPipeline(RenderProperties properties, AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal, BooleanSupplier frexSupplier, boolean deferTranslucency) {
        this.properties = properties;
        this.frexStillHasWork = frexSupplier;
        this.nodeManager = nodeManager;
        this.nodeCleaner = nodeCleaner;
        this.traversal = traversal;
        this.deferTranslucency = deferTranslucency;

        this.depthStencilSetup = new FullscreenBlit(properties, "voxy:post/fullscreen2.vert", "voxy:post/setup_stencil_depth.frag");
    }

    //Allows pipelines to configure model baking system
    public void setupExtraModelBakeryData(ModelBakerySubsystem modelService) {}

    public final void setSectionRenderer(AbstractSectionRenderer<?,?> sectionRenderer) {//Stupid java ordering not allowing something pre super
        if (this.sectionRenderer != null) throw new IllegalStateException();
        this.sectionRenderer = sectionRenderer;
    }

    //Called before the pipeline starts running, used to update uniforms etc
    public void preSetup(Viewport<?> viewport) {

    }

    protected abstract int setup(Viewport<?> viewport, int sourceDepthTexture, int srcWidth, int srcHeight);
    protected abstract void postOpaquePreTranslucent(Viewport<?> viewport, int sourceDepthTexture);
    protected void finish(Viewport<?> viewport, int sourceDepthTexture, int outputFramebuffer, int srcWidth, int srcHeight) {
        glDisable(GL_STENCIL_TEST);
    }

    //TEMP DIAG: stage marker to dump the LoD colour buffer coverage between
    //pipeline passes (overridden where a colour buffer exists).
    protected void diagColourMarker(String tag) {
    }

    public void runPipeline(Viewport<?> viewport, int sourceDepthTexture, int sourceColourTexture, int srcWidth, int srcHeight) {
        int depthTexture = this.setup(viewport, sourceDepthTexture, srcWidth, srcHeight);

        var rs = ((AbstractSectionRenderer)this.sectionRenderer);
        GPUTiming.INSTANCE.marker("RO");
        this.directOpaquePhase = true;
        rs.renderOpaque(viewport);
        this.directOpaquePhase = false;
        this.diagColourMarker("S1");
        var occlusionDebug = VoxyClient.getOcclusionDebugState();
        if (occlusionDebug==0) {
            GPUTiming.INSTANCE.marker("I");
            this.innerPrimaryWork(viewport, depthTexture);
            GPUTiming.INSTANCE.marker();
            this.diagColourMarker("S2");
        }

        if (occlusionDebug<=1) {
            TimingStatistics.G.start();
            rs.buildDrawCalls(viewport);
            TimingStatistics.G.stop();
            this.diagColourMarker("S3");
        }

        GPUTiming.INSTANCE.marker("TP");
        rs.renderTemporal(viewport);

        rs.postOpaquePreperation(viewport);

        this.postOpaquePreTranslucent(viewport, sourceDepthTexture);
        this.diagColourMarker("S4");
        GPUTiming.INSTANCE.marker("RT");

        //Iris direct mode: no LoD water/translucency yet. Drawing it into the
        //gbuffer in the opaque phase painted flat blue water over the nearest
        //vanilla chunks. Opaque terrain stays; translucency comes later.
        if (!this.deferTranslucency && !this.isDirectMode()) {
            rs.renderTranslucent(viewport);
        }
        GPUTiming.INSTANCE.marker();

        if (!this.isDirectMode()) {
            //TODO:FIXME PERF, dont reattach every frame
            this.scratchFramebuffer.bind(GL_DEPTH_ATTACHMENT, sourceDepthTexture)
                    .bind(GL_COLOR_ATTACHMENT0, sourceColourTexture);
            this.finish(viewport, sourceDepthTexture, this.scratchFramebuffer.id, srcWidth, srcHeight);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
        }
    }

    private static long lastMaskDiag;

    private static float readDepth(int x, int y) {
        java.nio.FloatBuffer buf = org.lwjgl.BufferUtils.createFloatBuffer(1);
        org.lwjgl.opengl.GL11.glReadPixels(x, y, 1, 1, org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT,
                org.lwjgl.opengl.GL11.GL_FLOAT, buf);
        return buf.get(0);
    }

    private static int readStencil(int x, int y) {
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(1);
        org.lwjgl.opengl.GL11.glReadPixels(x, y, 1, 1, org.lwjgl.opengl.GL11.GL_STENCIL_INDEX,
                org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
        return buf.get(0) & 0xFF;
    }

    protected void initDepthStencil(Viewport<?> viewport, int sourceDepthTexture, int targetFb, int srcWidth, int srcHeight, int width, int height) {
        float sx = ((float) width) / srcWidth, sy = ((float) height) / srcHeight;
        long now = System.currentTimeMillis();
        if ((sx < 0.999f || sx > 1.001f || sy < 0.999f || sy > 1.001f) && now - lastStencilScaleLog > 5000) {
            lastStencilScaleLog = now;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYSTENCIL scale=" + sx + "x" + sy
                    + " viewport=" + width + "x" + height + " src=" + srcWidth + "x" + srcHeight
                    + " srcDepthTex=" + sourceDepthTexture);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, targetFb);
        glClearBufferfi(GL_DEPTH_STENCIL, 0, this.properties.clearDepth(), 1);

        //If pixel passes, update stencil to 0 and set depth to 0
        glEnable(GL_DEPTH_TEST);
        glDepthFunc(GL_ALWAYS);

        glEnable(GL_STENCIL_TEST);
        glStencilOp(GL_KEEP, GL_KEEP, GL_REPLACE);
        glStencilFunc(GL_ALWAYS, 0, 0xFF);
        glStencilMask(0xFF);


        this.depthStencilSetup.bind();
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, sourceDepthTexture);
        glBindSampler(0, DEPTH_SAMPLER);
        glUniform2f(1,((float)width)/srcWidth, ((float)height)/srcHeight);
        glDepthMask(true);
        glColorMask(false,false,false,false);
        this.depthStencilSetup.blit();


        //Diagnostic: prove what the chunk mask actually contains. The mask is
        //the only thing keeping LoD behind vanilla chunks, so "LoD shows through
        //chunks" and "small LoD geometry is invisible" both point here. Reads
        //the depth the blit just wrote (chunk depth where terrain exists,
        //clearDepth elsewhere) plus the stencil that decides pass/discard.
        if (com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.diagReadbacks) {
            long nowMask = System.currentTimeMillis();
            if (nowMask - lastMaskDiag > 5000) {
                lastMaskDiag = nowMask;
                try {
                    float depthCentre = readDepth(width / 2, height / 2);
                    float depthSky = readDepth(width / 2, height - 8);
                    int stencilCentre = readStencil(width / 2, height / 2);
                    int stencilSky = readStencil(width / 2, height - 8);
                    com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYMASK clearDepth="
                            + this.properties.clearDepth()
                            + " depthCentre=" + depthCentre + " depthSky=" + depthSky
                            + " stencilCentre=" + stencilCentre + " stencilSky=" + stencilSky);
                } catch (Throwable t) {
                    com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYMASK read failed: " + t);
                }
            }
        }

        glDepthFunc(this.properties.closerEqualDepthCompare());
        glColorMask(true,true,true,true);

        //Make voxy terrain render only where there isnt mc terrain
        glStencilOp(GL_KEEP, GL_KEEP, GL_KEEP);
        glStencilFunc(GL_EQUAL, 1, 0xFF);
        //TEMP DIAG: bypass the mask entirely (VoxyClient.setStencilKill). The
        //clear already set stencil=1 everywhere and the mask no longer writes,
        //so every LoD fragment passes the stencil test and fills the screen.
        if (VoxyClient.isStencilKill()) {
            glDisable(GL_STENCIL_TEST);
        }
    }

    protected static void transformBlitDepth(FullscreenBlit blitShader, int srcDepthTex, int dstFB, Viewport<?> viewport, Matrix4f targetTransform) {
        // at this point the dst frame buffer doesn't have a stencil attachment so we don't need to keep the stencil test on for the blit
        // in the worst case the dstFB does have a stencil attachment causing this pass to become 'corrupted'
        glDisable(GL_STENCIL_TEST);
        glBindFramebuffer(GL_FRAMEBUFFER, dstFB);

        blitShader.bind();
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcDepthTex);

        SCRATCH_FLOAT.clear();
        new Matrix4f(viewport.MVP).invert().get(SCRATCH_FLOAT);
        SCRATCH_FLOAT.flip();
        glUniformMatrix4(1, false, SCRATCH_FLOAT);//inverse fromProjection

        SCRATCH_FLOAT.clear();
        targetTransform.get(SCRATCH_FLOAT);
        SCRATCH_FLOAT.flip();
        glUniformMatrix4(2, false, SCRATCH_FLOAT);//tooProjection

        glEnable(GL_DEPTH_TEST);
        blitShader.blit();
        glDisable(GL_STENCIL_TEST);
        glDisable(GL_DEPTH_TEST);
    }

    protected void innerPrimaryWork(Viewport<?> viewport, int depthBuffer) {

        //Compute the mip chain
        viewport.hiZBuffer.buildMipChain(depthBuffer, viewport.width, viewport.height);

        do {
            TimingStatistics.main.stop();
            TimingStatistics.dynamic.start();

            TimingStatistics.D.start();
            //Tick download stream
            DownloadStream.INSTANCE.tick();
            TimingStatistics.D.stop();

            this.nodeManager.tick(this.traversal.getNodeBuffer(), this.nodeCleaner);

            this.nodeCleaner.tick(this.traversal.getNodeBuffer());

            TimingStatistics.dynamic.stop();
            TimingStatistics.main.start();

            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_PIXEL_BUFFER_BARRIER_BIT);

            TimingStatistics.F.start();
            this.traversal.doTraversal(viewport);
            TimingStatistics.F.stop();
        } while (this.frexStillHasWork.getAsBoolean());
    }

    @Override
    protected void free0() {
        this.scratchFramebuffer.free();
        this.fb.free();
        this.sectionRenderer.free();
        this.depthStencilSetup.delete();
        super.free0();
    }

    public void addDebug(List<String> debug) {
        this.sectionRenderer.addDebug(debug);
        this.traversal.addDebug(debug);
        RenderStatistics.addDebug(debug);
    }

    //Watchdog recovery hook: implementations MUST only arm a flag here and
    //apply it at the next setup() (frame start). Freeing/reallocating targets
    //mid-frame (e.g. from renderTerrain) NPEs later stages that already hold
    //them (SSAO) or silently unbinds textures under an in-flight draw.
    public void invalidateTransient() {
    }

    //Binds the framebuffer and any other bindings needed for rendering
    public abstract void setupAndBindOpaque(Viewport<?> viewport);

    //TEMP FIX: clear the LoD colour buffer exactly once per frame, at the start
    //of the opaque render, instead of inside setupAndBindOpaque. setupAndBindOpaque
    //is also invoked by renderTemporal (via renderTerrain), so a clear there wipes
    //the opaque result before nothing gets redrawn on top of it.
    public void clearLodColour() {
    }
    public abstract void setupAndBindTranslucent(Viewport<?> viewport);


    public void bindUniforms() {
        this.bindUniforms(-1);
    }

    public void bindUniforms(int index) {
    }

    public boolean hasTAA() {
        return false;
    }

    //null means no function, otherwise return the taa injection function
    public String taaFunction(String functionName) {
        return this.taaFunction(-1, functionName);
    }

    public String taaFunction(int uboBindingPoint, String functionName) {
        return null;
    }

    //null means dont transform the shader
    public String patchOpaqueShader(AbstractSectionRenderer<?,?> renderer, String input) {
        return null;
    }

    //Returning null means apply the same patch as the opaque
    public String patchTranslucentShader(AbstractSectionRenderer<?,?> renderer, String input) {
        return null;
    }

    //Null means no scaling factor
    public float[] getRenderScalingFactor() {return null;}

}