package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.config.VoxyConfig;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlFramebuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.AsyncNodeManager;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.HierarchicalOcclusionTraverser;
import com.gtnewhorizons.voxyangelica.client.core.rendering.hierachical.NodeCleaner;
import com.gtnewhorizons.voxyangelica.client.core.rendering.post.FullscreenBlit;
import com.gtnewhorizons.voxyangelica.client.core.util.GPUTiming;
import com.gtnewhorizons.voxyangelica.client.core.util.VoxyRenderSystem;
import org.joml.Matrix4f;

import java.util.List;
import java.util.function.BooleanSupplier;

import static org.lwjgl.opengl.GL11.GL_BLEND;
import static org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_ONE;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_RGBA8;
import static org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_STENCIL_TEST;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11.glBindTexture;
import static org.lwjgl.opengl.GL11.glDisable;
import static org.lwjgl.opengl.GL11.glEnable;
import static org.lwjgl.opengl.GL11.glTexParameterf;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.GL_TEXTURE1;
import static org.lwjgl.opengl.GL13.GL_TEXTURE2;
import static org.lwjgl.opengl.GL13.GL_TEXTURE3;
import static org.lwjgl.opengl.GL13.glActiveTexture;
import static org.lwjgl.opengl.GL14.glBlendFuncSeparate;
import static org.lwjgl.opengl.GL20.glUniform1f;
import static org.lwjgl.opengl.GL20.glUniform4f;
import static org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30.glBindFramebuffer;
import static org.lwjgl.opengl.GL43.GL_DEPTH_STENCIL_TEXTURE_MODE;

public class NormalRenderPipeline extends AbstractRenderPipeline {
    private GlTexture colourTex;
    private GlTexture colourSSAOTex;
    private final GlFramebuffer fbSSAO = new GlFramebuffer();

    private final FogMode fogMode;
    private final FullscreenBlit finalBlit;

    private final SSAO ssao;

    private boolean fogLogged;
    private static boolean fogLastActive;
    private static long fogLastLog;
    private static int fogCoverStreak;
    private static boolean fogLastCovers;

    public enum FogMode {
        FOG_AND_FADE(false, true, true),
        FOG(false, true, false),
        FADE(true, false, true),
        OFF(true, false, false);
        public final boolean removesVanillaEnvFog;
        public final boolean hasFog;
        public final boolean hasFade;

        FogMode(boolean removesVanillaEnvFog, boolean hasFog, boolean hasFade) {
            this.removesVanillaEnvFog = removesVanillaEnvFog;
            this.hasFog = hasFog;
            this.hasFade = hasFade;
        }
    }

    protected NormalRenderPipeline(RenderProperties properties, AsyncNodeManager nodeManager, NodeCleaner nodeCleaner, HierarchicalOcclusionTraverser traversal, BooleanSupplier frexSupplier) {
        super(properties, nodeManager, nodeCleaner, traversal, frexSupplier, false);
        this.fogMode = VoxyConfig.CONFIG.getFogMode();
        this.finalBlit = new FullscreenBlit(properties, "voxy:post/blit_texture_depth_cutout.frag",
                a -> a.defineIf("HAS_FOG", this.fogMode.hasFog)
                        .defineIf("HAS_FADE", this.fogMode.hasFade).define("EMIT_COLOUR"));


        this.ssao = SSAO.createSSAO(properties, VoxyConfig.CONFIG.getSSAOMode());
        //Resolved mode is worth logging: the SSAO pass overwrites the very
        //texture the composite samples, so a mode change shows up on screen as
        //"the LoD went black" with no other trace. config=null means the key was
        //absent from voxy-config.json.
        com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYSSAOMODE config="
                + VoxyConfig.CONFIG.ssaoMode + " -> " + VoxyConfig.CONFIG.getSSAOMode());
    }

    @Override
    protected int setup(Viewport<?> viewport, int sourceDepthTex, int srcWidth, int srcHeight) {
        if (this.transientResetArmed) {
            this.transientResetArmed = false;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYWATCHDOG applying transient reset for "
                    + viewport.width + "x" + viewport.height);
            //Shrink first so the realloc path below sees size changes and
            //rebuilds every backing store fresh (colour + depth).
            this.fb.resize(1, 1);
            if (this.colourTex != null) {
                this.colourTex.free();
                this.colourTex = null;
            }
            if (this.colourSSAOTex != null) {
                this.colourSSAOTex.free();
                this.colourSSAOTex = null;
            }
        }
        if (this.colourTex == null || this.colourTex.getHeight() != viewport.height || this.colourTex.getWidth() != viewport.width) {
            int oldW = this.colourTex == null ? -1 : this.colourTex.getWidth();
            int oldH = this.colourTex == null ? -1 : this.colourTex.getHeight();
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYRESIZE pipeline " + oldW + "x" + oldH
                    + " -> " + viewport.width + "x" + viewport.height
                    + " src=" + srcWidth + "x" + srcHeight
                    + " srcDepthTex=" + sourceDepthTex);
            if (this.colourTex != null) {
                this.colourTex.free();
                this.colourSSAOTex.free();
            }
            this.fb.resize(viewport.width, viewport.height);

            this.colourTex = new GlTexture().store(GL_RGBA8, 1, viewport.width, viewport.height);
            this.colourSSAOTex = new GlTexture().store(GL_RGBA8, 1, viewport.width, viewport.height);

            this.fb.framebuffer.bind(GL_COLOR_ATTACHMENT0, this.colourTex).verify();
            this.fbSSAO.bind(this.fb.getDepthAttachmentType(), this.fb.getDepthTex()).bind(GL_COLOR_ATTACHMENT0, this.colourSSAOTex).verify();

            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, this.colourTex.id);
            glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glActiveTexture(GL_TEXTURE2);
            glBindTexture(GL_TEXTURE_2D, this.colourSSAOTex.id);
            glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glActiveTexture(GL_TEXTURE3);
            glBindTexture(GL_TEXTURE_2D, this.fb.getDepthTex().id);
            glTexParameterf(GL_TEXTURE_2D, GL_DEPTH_STENCIL_TEXTURE_MODE, GL_DEPTH_COMPONENT);
            glActiveTexture(GL_TEXTURE0);
        }

        if (this.directFbo != 0) {
            //Own framebuffer is only used for the occlusion traversal's
            //temporal pass; no vanilla-depth stencil mask in direct mode.
            glBindFramebuffer(GL_FRAMEBUFFER, this.fb.framebuffer.id);
            org.lwjgl.opengl.GL30.glClearBufferfi(org.lwjgl.opengl.GL30.GL_DEPTH_STENCIL, 0, this.properties.clearDepth(), 1);
            glDisable(GL_STENCIL_TEST);
            org.lwjgl.opengl.GL11.glDepthFunc(this.properties.closerEqualDepthCompare());
            org.lwjgl.opengl.GL11.glColorMask(true, true, true, true);
            return this.fb.getDepthTex().id;
        }

        this.initDepthStencil(viewport, sourceDepthTex, this.fb.framebuffer.id, srcWidth, srcHeight, viewport.width, viewport.height);
        return this.fb.getDepthTex().id;
    }

    private int directFbo;

    @Override
    public void setDirectFbo(int fbo) {
        this.directFbo = fbo;
    }

    @Override
    protected boolean isDirectMode() {
        return this.directFbo != 0;
    }

    @Override
    protected void postOpaquePreTranslucent(Viewport<?> viewport, int sourceDepthTexture) {
        if (this.directFbo != 0) {
            return;
        }
        GPUTiming.INSTANCE.marker("ao");
        this.ssao.computeSSAO(viewport, this.colourSSAOTex, this.colourTex, this.fb.getDepthTex(), sourceDepthTexture);
        glBindFramebuffer(GL_FRAMEBUFFER, this.fbSSAO.id);
    }

    @Override
    protected void finish(Viewport<?> viewport, int sourceDepthTexture, int outputFramebuffer, int srcWidth, int srcHeight) {
        this.dumpLodCoverage();
        this.finalBlit.bind();
        boolean fogCoversAllRendering = viewport.fogParameters.environmentalEnd() < VoxyRenderSystem.getVanillaRenderDistance();
        //HYSTERESIS on the skip decision: the eye bobbing at the water
        //surface flips the vanilla fog between air-linear and dense-water
        //every frame, which used to toggle the whole composite on/off per
        //frame (LoD flashing in/out while swimming). Require a short streak
        //of covers-frames before skipping; resume immediately on the first
        //clear frame.
        if (fogCoversAllRendering) {
            fogCoverStreak++;
        } else {
            fogCoverStreak = 0;
        }
        boolean skipComposite = fogCoverStreak >= 4;
        float fogStart = viewport.fogParameters.environmentalStart();
        float fogEnd = viewport.fogParameters.environmentalEnd();
        float lodHorizonEndDistance = 0;
        //1.7.10 with low vanilla render distance (6ch -> 96 blocks) ends the
        //vanilla fog right where the LoD becomes visible, so every LoD pixel
        //saturates to the fog colour (the whole world looks flat grey). Keep
        //the vanilla START (seamless handoff from the fogged vanilla world) but
        //stretch the LoD fog END past the render distance so distant LoD
        //terrain stays colourful and only fades near its own section horizon.
        if (!com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFog) {
            //The LoD only becomes visible past the vanilla world edge, and
            //the vanilla fog is saturated right there (low render distances
            //end it at ~the chunk wall). Give the LoD its own fade that
            //starts AT the vanilla chunk wall (so LoD terrain is fully visible
            //the moment it can be seen) and completes near its own data
            //horizon (sectionRenderDistance sections of 512 blocks), so the
            //far field melts into the haze instead of staying raw. A short
            //end (a few hundred metres) turns the whole LoD world flat grey.
            float vanillaRd = VoxyRenderSystem.getVanillaRenderDistance();
            //Range comes from the SAME helpers the vanilla fog stretch uses
            //(VoxyLodRenderer.stretchVanillaFog), never from the vanilla fog end
            //we just read back: with unified fog that end IS the stretched one,
            //and re-deriving the LoD start from it collapsed the whole haze into
            //the final 256 blocks of a 6 km range.
            //Vanilla's own rule (EntityRenderer.setupFog sets FOG_START =
            //0.75 * FOG_END) applied to the LoD's OWN horizon, not to the chunk
            //wall. Starting the LoD haze at the chunk wall (192) put a small but
            //non-zero fog on the entire near/mid field - the ranges where the
            //vanilla chunks are completely unfogged - so the LoD drifted toward
            //the sky colour for kilometres while the chunks right in front of it
            //kept their full colour. Confining the haze to the outer quarter of
            //the LoD range keeps the two consistent by construction: it can only
            //soften the far edge of the LoD data, never wash the mid field.
            float lodFogStart = Math.max(com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.unifiedFogStart(),
                    com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.unifiedLodFogEnd() * 0.75f);
            float lodHorizon = com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.unifiedLodFogEnd();
            if (lodHorizon > lodFogStart + 1.0f) {
                fogStart = lodFogStart;
                fogEnd = lodHorizon;
            }
            //Keep the fog-lerp cap (endParams.z) out of the way: it was sized
            //for a few-hundred-metre fade and would pin the haze to ~7%.
            lodHorizonEndDistance = Math.max(vanillaRd, lodHorizon) * (float) Math.sqrt(3);
        }
        boolean fogEnabled = this.fogMode.hasFog && !com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFog;
        //Fog strength cap (VoxyLodRenderer.lodFogStrength): the composite shader
        //caps its fog lerp at endParams.z, so scaling that value keeps part of the
        //LoD's own colour instead of converging every far pixel into the flat
        //vanilla fog colour. Computed here so both the uniform write and the
        //diagnostic log report the value actually in use.
        float invEndFogDelta = 0f;
        float startDelta = 0f;
        float fogCap = 0f;
        if (fogEnabled && Math.abs(fogEnd - fogStart) > 1) {
            invEndFogDelta = 1f / (fogEnd - fogStart);
            float endDistance = lodHorizonEndDistance > 0
                    ? lodHorizonEndDistance
                    : Math.max(VoxyRenderSystem.getVanillaRenderDistance(), 20 * 16) * (float) Math.sqrt(3);
            startDelta = -fogStart * invEndFogDelta;
            fogCap = Math.max(0f, Math.min(1f, endDistance * invEndFogDelta + startDelta))
                    * Math.max(0f, Math.min(1f, com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFogStrength));
        }
        //Fade-in veil width (VoxyLodRenderer.lodFadeWidth): clamped so it can never
        //exceed the vanilla radius (a wider veil would wash out LoD that vanilla
        //chunks can no longer hide) and never collapses below 16 blocks unless the
        //user explicitly asks for no veil at all.
        float fadeWidth = Math.max(0f, Math.min(Math.max(16f, VoxyRenderSystem.getVanillaRenderDistance()),
                com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.lodFadeWidth));
        if (!fogLogged) {
            fogLogged = true;
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYFOG mode=" + this.fogMode
                    + " start=" + fogStart + " end=" + fogEnd
                    + " fogCap=" + fogCap + " fadeWidth=" + fadeWidth
                    + " fogColour=" + viewport.fogParameters.red() + "," + viewport.fogParameters.green()
                    + "," + viewport.fogParameters.blue() + "," + viewport.fogParameters.alpha()
                    + " coversAllRendering=" + fogCoversAllRendering
                    + " vanillaRd=" + VoxyRenderSystem.getVanillaRenderDistance()
                    + " noLoDFog=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFog);
        }
        {
            boolean fogActive = fogEnabled || (this.fogMode.hasFade && !com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFade);
            long now = System.currentTimeMillis();
            boolean fogChanged = fogActive != fogLastActive || fogCoversAllRendering != fogLastCovers;
            if (fogChanged || now - fogLastLog > 3000) {
                fogLastActive = fogActive;
                fogLastCovers = fogCoversAllRendering;
                fogLastLog = now;
                com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYFOGLIVE active=" + fogActive
                        + " start=" + fogStart + " end=" + fogEnd
                        + " covers=" + fogCoversAllRendering + " skip=" + skipComposite
                        + " fogColour=0x"
                        + String.format("%02x%02x%02x",
                                (int) (viewport.fogParameters.red() * 255),
                                (int) (viewport.fogParameters.green() * 255),
                                (int) (viewport.fogParameters.blue() * 255))
                        + " noLoDFog=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFog
                        + " noLoDFade=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFade
                        + " depthNdcFix=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.depthDecodeFix);
            }
        }
        if (fogEnabled) {
            if (Math.abs(fogEnd - fogStart) > 1) {
                glUniform4f(4, invEndFogDelta, startDelta, fogCap, 0f);
                glUniform4f(5, viewport.fogParameters.red(), viewport.fogParameters.green(), viewport.fogParameters.blue(), viewport.fogParameters.alpha());
            } else {
                glUniform4f(4, 0, 0, 0, 0);
                glUniform4f(5, 0, 0, 0, 0);
            }
        } else {
            //ALWAYS zero them: the shader keeps the last written values, so a
            //stale non-zero fogColour used to re-fog the LoD even with the
            //toggle off (the VOXYFB stayed grey-blue in that session).
            glUniform4f(4, 0, 0, 0, 0);
            glUniform4f(5, 0, 0, 0, 0);
        }
        if (this.fogMode.hasFade && !com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.noLoDFade) {
            //FADE-IN: the LoD is invisible right at the vanilla chunk edge and
            //ramps to full opacity ~256 blocks further out. Without this the
            //first LoD wall is fully opaque the moment it begins (right against
            //the chunk wall) and looks like it stacks onto the chunks.
            int MODE = 1;
            float vanillaRd = VoxyRenderSystem.getVanillaRenderDistance();
            //Start the fade AT the vanilla edge, not at a fixed 96m: with a
            //tiny vanilla distance (2ch -> 32 blocks) the old floor left a
            //gap ring (no vanilla, LoD still faded out) showing the sky.
            //Both start and width track the live render distance (uniforms are
            //rewritten every frame), so changing RD in options applies at once.
            float start = vanillaRd;
            //Veil width: live-tunable (see VoxyLodRenderer.lodFadeWidth) and
            //bounded by the vanilla radius. The old min(256, max(64, vanillaRd))
            //left the whole first 192 blocks of LoD translucent, which is what
            //made the band next to the chunks look washed out.
            float scale = 1.0f / fadeWidth;
            if (fadeWidth < 1f) {
                //Veil disabled: LoD is fully opaque from the chunk edge outwards.
                glUniform4f(6, 0, 0, 0, 0);
            } else {
                glUniform4f(6, MODE, 1.0f + start * scale, -scale, 0f);
            }
        } else {
            glUniform4f(6, 0, 0, 0, 0);
        }

        //Window-depth -> ndc conversion flag for the composite's inverse
        //projection (see VoxyLodRenderer.depthDecodeFix and the shader). Written
        //unconditionally: it affects the reconstructed fragment position, not
        //just the fog.
        glUniform1f(7, com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.depthDecodeFix ? 1f : 0f);

        glActiveTexture(GL_TEXTURE3);
        //Vanilla binds the SSAO output here: computeSSAO copies the LoD colour
        //and sets alpha=1 (opaque). Binding the raw colourTex instead leaves the
        //face/lod metadata byte in alpha (~0.03-0.5), making every LoD pixel
        //semi-transparent (sky/fog bleeds through = white/blue wash).
        dumpCompositeInputs(viewport);
        //Opaque LoD colour (alpha pinned to 1 by the SSAO passthrough). Raw
        //colourTex alpha carries face/lod metadata (~0.03-0.5) and bleeds the
        //fog/sky underneath through the LoD (white/grey wash).
        glBindTexture(GL_TEXTURE_2D, this.colourSSAOTex.id);

        //Unit 7: the post-hand live depth, so the composite can keep the player's
        //own hand in front of the LoD (blit_texture_depth_cutout.frag). No sampler
        //object is bound, so the depth texture's own NEAREST filter applies.
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE7);
        glBindTexture(GL_TEXTURE_2D,
                com.gtnewhorizons.voxyangelica.client.render.VoxyWorldFrameBufferBridge.getLiveWorldDepthTextureId());
        org.lwjgl.opengl.GL33.glBindSampler(7, 0);

        //Unit 8: scene depth captured right after the vanilla cloud pass. The
        //stencil mask is binary ("chunk here or not"), so it has to mark every
        //cloud pixel as blocked and cuts cloud-shaped holes through LoD terrain
        //that is actually nearer than the cloud. This texture carries the real
        //depth, letting the composite keep the LoD only where it really is in
        //front of the chunks/water/clouds. Live toggle: /voxymodels cloudcut.
        final int sceneDepthTexture = VoxyRenderSystem.getSceneWorldDepthTextureId();
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE8);
        glBindTexture(GL_TEXTURE_2D, sceneDepthTexture);
        org.lwjgl.opengl.GL33.glBindSampler(8, 0);
        //Hard interlock: an unbound depth sampler reads 0.0, "0 is nearer than any
        //LoD fragment" then discards the entire screen. So the per-pixel cut is
        //only ever enabled when a real scene-depth texture is bound; missing it
        //just leaves the binary mask in charge.
        glUniform1f(8, (sceneDepthTexture != 0
                && com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.cloudDepthCut) ? 1f : 0f);
        glActiveTexture(GL_TEXTURE0);

        if (!skipComposite) {
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            AbstractRenderPipeline.transformBlitDepth(this.finalBlit, this.fb.getDepthTex().id, outputFramebuffer, viewport, new Matrix4f(viewport.vanillaProjection).mul(viewport.modelView));
            glDisable(GL_BLEND);
        } else {
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_DEPTH_TEST);
        }
    }

    @Override
    protected void diagColourMarker(String tag) {
        this.dumpLodCoverageTag(tag);
    }

    //TEMP DIAG: every COVERAGE_PERIOD_MS dump how much of the LoD colour
    //buffer actually holds non-zero pixels. High coverage + invisible on screen
    //=> the composite/depth reprojection is killing it. Low coverage => the LoD
    //render itself is nearly empty (camera/projection/cull).
    private static final long COVERAGE_PERIOD_MS = 5000;

    private void dumpLodCoverage() {
        this.dumpLodCoverageTag("COLOUR");
    }

    private void dumpLodCoverageTag(String tag) {
        if (!com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.diagReadbacks) {
            return;
        }
        if (this.colourTex == null || this.colourTex.getWidth() <= 0 || this.colourTex.getHeight() <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (lastCoverageLogs.containsKey(tag) && now - lastCoverageLogs.get(tag) < COVERAGE_PERIOD_MS) {
            return;
        }
        lastCoverageLogs.put(tag, now);
        final int w = this.colourTex.getWidth();
        final int h = this.colourTex.getHeight();
        try {
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, this.colourTex.id);
            org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            long n = (long) w * h;
            long covered = 0;
            double rSum = 0, gSum = 0, bSum = 0;
            for (long p = 0; p < n; p++) {
                int base = (int) p * 4;
                if ((buf.get(base + 3) & 0xFF) > 0) {
                    covered++;
                    rSum += buf.get(base) & 0xFF;
                    gSum += buf.get(base + 1) & 0xFF;
                    bSum += buf.get(base + 2) & 0xFF;
                }
            }
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXY" + tag + " size=" + w + "x" + h
                    + " cov=" + (100.0 * covered / n) + "% avg0x"
                    + (covered > 0
                    ? String.format("%02x%02x%02x", (int) (rSum / covered), (int) (gSum / covered), (int) (bSum / covered))
                    : "000000"));
        } catch (Throwable t) {
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXY" + tag + " failed: " + t);
        }
    }

    private final java.util.HashMap<String, Long> lastCoverageLogs = new java.util.HashMap<>();

    //TEMP DIAG: right before the final blit, dump what the blit is sampling:
    //the LoD/SSAO colour (warm+alpha1 => ready) and the pipeline depth texture
    //(valid depth in the LoD region => blit won't discard it).
    private static long lastCompositeDiag;

    private void dumpCompositeInputs(Viewport<?> viewport) {
        if (!com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.diagReadbacks) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastCompositeDiag < 5000) {
            return;
        }
        lastCompositeDiag = now;
        try {
            final int w = this.colourSSAOTex.getWidth(), h = this.colourSSAOTex.getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            long n = (long) w * h;
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, this.colourSSAOTex.id);
            org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            long covered = 0, opaque = 0;
            double rSum = 0, gSum = 0, bSum = 0;
            for (long p = 0; p < n; p++) {
                int base = (int) p * 4;
                int a = buf.get(base + 3) & 0xFF;
                if (a > 0) {
                    covered++;
                    if (a == 255) {
                        opaque++;
                    }
                    rSum += buf.get(base) & 0xFF;
                    gSum += buf.get(base + 1) & 0xFF;
                    bSum += buf.get(base + 2) & 0xFF;
                }
            }
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYSSAO size=" + w + "x" + h
                    + " cov=" + (100.0 * covered / n) + "% opaque=" + (100.0 * opaque / n)
                    + "% avg0x" + (covered > 0
                    ? String.format("%02x%02x%02x", (int) (rSum / covered), (int) (gSum / covered), (int) (bSum / covered))
                    : "000000"));

            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, this.fb.getDepthTex().id);
            java.nio.ByteBuffer dbuf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
            org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                    org.lwjgl.opengl.GL11.GL_DEPTH_COMPONENT, org.lwjgl.opengl.GL11.GL_UNSIGNED_INT, dbuf);
            long dEmpty = 0, dMid = 0;
            double dSum = 0;
            //Verdict on the depth convention, from the LoD's own fragments only
            //(alpha 255 in the SSAO colour = the LoD wrote colour+depth there).
            //Whatever the convention, the nearest LoD surface cannot sit much
            //inside the vanilla chunk wall (rd = 192): the identity decode put
            //everything at 2*far*D/(D+far), i.e. ~2x, so it can never report a
            //distance below ~380 at these ranges. Whichever column shows a
            //minimum at/just above rd is the correct convention.
            final float m22 = viewport.projection.m22();
            final float m32 = viewport.projection.m32();
            long lodPixels = 0, nearRaw = 0, nearFix = 0;
            float minRaw = Float.MAX_VALUE, minFix = Float.MAX_VALUE;
            for (long p = 0; p < n; p++) {
                int v = dbuf.getInt((int) (p * 4));
                //See VoxyRenderSystem.dumpSourceDepth: a GL_UNSIGNED_INT depth
                //read is scaled to the full 32-bit range, not packed in 24 bits.
                float d = (v >>> 8) / 16777215.0f;
                dSum += d;
                if (d >= 0.999f || d <= 0.001f) {
                    dEmpty++;
                } else {
                    dMid++;
                }
                if ((buf.get((int) (p * 4) + 3) & 0xFF) != 255) {
                    continue;
                }
                lodPixels++;
                float raw = com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer
                        .axialDistanceFromDepth(d, m22, m32, false);
                float fix = com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer
                        .axialDistanceFromDepth(d, m22, m32, true);
                if (raw > 0f) {
                    if (raw < minRaw) {
                        minRaw = raw;
                    }
                    if (raw < 300f) {
                        nearRaw++;
                    }
                }
                if (fix > 0f) {
                    if (fix < minFix) {
                        minFix = fix;
                    }
                    if (fix < 300f) {
                        nearFix++;
                    }
                }
            }
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYBDEPTH depthTex"
                    + " empty=" + (100.0 * dEmpty / n) + "% valid=" + (100.0 * dMid / n)
                    + "% avg=" + String.format("%.3f", dSum / n));
            com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYDEPTHCONV lodPixels=" + lodPixels
                    + " rawMin=" + (minRaw == Float.MAX_VALUE ? -1 : minRaw)
                    + " rawUnder300=" + nearRaw
                    + " fixMin=" + (minFix == Float.MAX_VALUE ? -1 : minFix)
                    + " fixUnder300=" + nearFix
                    + " m22=" + String.format("%.5f", m22) + " m32=" + String.format("%.3f", m32)
                    + " active=" + com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer.depthDecodeFix);
        } catch (Throwable t) {
            com.gtnewhorizons.voxyangelica.common.Logger.warn("VOXYCOMP failed: " + t);
        }
    }

    @Override
    public void invalidateTransient() {
        //Armed only: applied at the next setup() (frame start). Freeing here
        //would pull the targets out from under the in-flight frame (SSAO NPE).
        this.transientResetArmed = true;
    }

    private volatile boolean transientResetArmed;

    @Override
    public void setupAndBindOpaque(Viewport<?> viewport) {
        if (this.directFbo != 0 && this.directOpaquePhase) {
            glBindFramebuffer(GL_FRAMEBUFFER, this.directFbo);
            glDisable(GL_STENCIL_TEST);
            //Iris leaves blending on around its passes; blended LoD into the
            //gbuffer made the whole scene flicker/shine through each frame.
            glDisable(GL_BLEND);
            glDisable(0x0BC0); // GL_ALPHA_TEST
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            org.lwjgl.opengl.GL11.glDepthFunc(this.properties.closerEqualDepthCompare());
            org.lwjgl.opengl.GL11.glDepthMask(true);
            //Iris chunks use a different projection than the LoD: bias the
            //LoD depth a little so the nearest vanilla chunks win in the
            //overlap zone instead of LoD poking through them.
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_POLYGON_OFFSET_FILL);
            org.lwjgl.opengl.GL11.glPolygonOffset(0.5f, 1.0f);
            return;
        }
        this.fb.bind();
    }

    @Override
    //TEMP FIX: clears once per frame in renderOpaque, before renderTerrain.
    //Must NOT live in setupAndBindOpaque: renderTemporal -> renderTerrain ->
    //setupAndBindOpaque would clear the opaque pass out from under us.
    public void clearLodColour() {
        if (this.directFbo != 0) {
            return;
        }
        this.fb.bind();
        org.lwjgl.opengl.GL11.glClearColor(0, 0, 0, 0);
        org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT);
    }

    @Override
    public void setupAndBindTranslucent(Viewport<?> viewport) {
        if (this.directFbo != 0) {
            glBindFramebuffer(GL_FRAMEBUFFER, this.directFbo);
            glDisable(GL_STENCIL_TEST);
            return;
        }
        glBindFramebuffer(GL_FRAMEBUFFER, this.fbSSAO.id);
    }

    @Override
    public void free() {
        this.finalBlit.delete();
        this.ssao.free();
        this.fbSSAO.free();
        if (this.colourTex != null) {
            this.colourTex.free();
            this.colourSSAOTex.free();
        }
        super.free0();
    }

    @Override
    public void addDebug(List<String> debug) {
        super.addDebug(debug);
        this.ssao.addDebugInfo(debug);
    }
}