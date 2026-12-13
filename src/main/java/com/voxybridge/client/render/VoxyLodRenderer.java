package com.voxybridge.client.render;

import com.voxybridge.client.config.VoxyConfig;
import com.voxybridge.client.core.RenderProperties;
import com.voxybridge.client.core.VoxyRenderSystem;
import com.voxybridge.client.core.rendering.Viewport;
import com.voxybridge.client.core.rendering.bounding.IBoundStore;
import com.voxybridge.client.core.rendering.post.FullscreenBlit;
import com.voxybridge.client.core.rendering.util.FogParameters;
import com.voxybridge.common.Logger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderManager;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

import java.nio.FloatBuffer;

//MC-coupled front of the render system: reads the in-place vanilla camera
//matrices/fog from the GL state during the world-render and feeds them to the
//MC-agnostic orchestrator. Invoked from the render-loop mixin right after the
//vanilla framebuffer has been restored, with the captured vanilla depth texture
//available as the source culling depth.
public final class VoxyLodRenderer {
    private VoxyLodRenderer() {}

    private static boolean frameLogged;
    private static boolean matricesLogged;
    //Camera matrices captured at renderWorld HEAD (fresh from
    //setupCameraTransform). At RETURN the modelview is already reset to
    //identity by later draws, which left every LoD culled/off-screen.
    private static final Matrix4f capturedProjection = new Matrix4f();
    private static final Matrix4f capturedModelView = new Matrix4f();
    private static boolean haveCapturedMatrices;
    //TEMP diagnostics: kill vanilla distance fog (see MixinEntityRenderer).
    //Disabled by default: killing setupFog also blinds Angelica's fog
    //occlusion (2-chunk view) and sky. Toggle via /voxymodels nofog on.
    public static boolean noVanillaFog;
    //TEMP DIAG toggle (/voxymodels fog on|off): disables voxy's LoD fog/fade
    //mix so we can tell "everything looks grey" (full-strength fog) apart from a
    //grey LoD colour buffer.
    public static volatile boolean noLoDFog;
    //Independent toggle (/voxymodels fade on|off) for the fade-in veil alone.
    //The veil used to share the noLoDFog gate, so killing the fog to un-grey the
    //far LoD also killed the veil and let LoD draw over the vanilla chunks near
    //the player. Keeping them separate lets the far field stay colourful while
    //the loaded chunks stay clean.
    public static volatile boolean noLoDFade;
    //Master switch for the heavy GPU readback diagnostics (VOXYFB/VOXYOVL/
    //VOXYCOLOUR/VOXYSSAO/VOXYBDEPTH/VOXYDEPTH: full-res glGetTexImage plus
    //per-pixel CPU loops every few seconds). They stall the pipeline and
    //cause FPS dips, especially while flying with a big framebuffer.
    //DEFAULT OFF: cheap text-only logs stay on. /voxymodels diag on|off.
    public static volatile boolean diagReadbacks = false;

    //Live toggle (/voxymodels cloudcut): let the composite reject LoD pixels that
    //the vanilla scene (chunks, water, clouds, entities) already covers, using the
    //real scene depth instead of the binary stencil mask.
    public static volatile boolean cloudDepthCut = true;
    //Lag-compensation K for the Y experiment above. /voxymodels lagk.
    public static volatile float lagK = 0.0F;
    private static double prevEyeY = Double.NaN;
    //Fog strength cap for the LoD haze (0..1), applied to the composite shader's
    //fog lerp cap (endParams.z). DEFAULT 0.0: voxy adds no haze of its own on top
    //of the LoD and the LoD shows its own colour all the way out.
    //WHY 0: this was a SECOND fog on top of the one Angelica already applies to
    //the vanilla world, and the two cannot agree - the chunks live inside rd
    //(192 blocks at RD12, fog 143->192) while the LoD runs to its ~6 km horizon.
    //Any strength > 0 therefore washes the LoD toward the sky colour over ranges
    //where nothing else is fogged, which measured on screen as a pale grey-blue
    //slab with only the LoD's colours faintly showing through - exactly the
    //"the LoD is grey" report. The LoD's colour is the wanted result of the whole
    //renderer, so by default it is left alone.
    //Live: /voxymodels fogcap <0..1>, no restart needed - use a small value
    //(0.3-0.5) only if the far edge of the LoD data needs to melt into the sky
    //instead of stopping at a hard line.
    public static volatile float lodFogStrength = 0.0f;
    //Width of the fade-in veil, in blocks, measured from the vanilla chunk edge
    //outwards (0 = no veil, LoD opaque right at the chunk edge). The veil used to
    //be min(256, max(64, vanillaRd)) = 192 blocks at RD12, which left the first
    //192 blocks of LoD translucent: measured at the chunk/LoD seam the LoD band
    //was (192,199,212) against a sky of (199,208,228), i.e. almost fully
    //transparent, and that reads as "the LoD is greyer and whiter than the
    //chunks". A short ramp still softens the seam without washing the band out.
    //Live: /voxymodels fadewidth <blocks>, no restart needed.
    //Default is 0 (veil OFF). Once the vanilla fog is unified (see
    //unifiedVanillaFog below) nothing hides the band next to the chunk wall any
    //more, so a translucent LoD there is pure wash: the pixels behind it are
    //sky, not chunks, and the band reads as "hard fog at the seam".
    public static volatile float lodFadeWidth = 0f;
    //Vanilla fog unification (live: /voxymodels unifiedfog on|off, default ON).
    //1.7.10 ends the vanilla distance fog exactly at the chunk wall:
    //farPlaneDistance = renderDistanceChunks*16 = 192 blocks at RD12 and
    //setupFog sets GL_FOG_START = 0.75*end = 144, GL_FOG_END = 192 (verified in
    //the runtime log: "VOXYGLFOG ... start=143.0 end=192.0"). Everything in the
    //loaded chunks past ~144 blocks is therefore painted solid sky colour, and
    //the LoD only starts where that fog has already saturated - so the two never
    //blend into each other and the ring at 144-192 shows neither chunks nor LoD,
    //just the fog colour.
    //Stretching that one range (start = chunk wall, end = the LoD haze end, same
    //colour and GL_LINEAR mode) hands the chunks over to the LoD with zero fog on
    //both sides of the seam. Written through Angelica's GLStateManager when
    //present: Celeritas applies the chunk fog in its own chunk shaders and uses
    //getFogEnd() as its fog cutoff, so a raw GL11.glFogf would be invisible to
    //both the tracked state and the chunk shaders.
    public static volatile boolean unifiedVanillaFog = true;
    //Live toggle (/voxymodels depthconv on|off, default ON): convert the LoD
    //pipeline's window depth back to the ndc voxy's zero-to-one projection
    //expects before the composite reconstructs the fragment position.
    //The LoD depth is rasterised by GL (quads.frag never writes gl_FragDepth)
    //with m22/m32 taken from computeProjectionMat's zero-to-one branch, i.e. it
    //yields ndc z in [0,1]; with no glClipControl on this stack GL still applies
    //the default depth range, so the texture holds (ndc+1)/2. Decoding that as
    //ndc doubled every reconstructed distance (D' = 2*far*D/(D+far), far = 48000):
    //192 blocks read as 383, 1 km as 1966 - the LoD was hazed like a surface
    //twice as far away and pinned at the fog cap past ~2.3 km, which is the flat
    //grey far field, and the fade-in veil reached twice as far as configured.
    public static volatile boolean depthDecodeFix = true;
    //TEMP DIAG kill-switch (/voxymodels render off): skips the whole LoD pass
    //so the same spot can be screenshotted with/without LoD, no restart.
    public static volatile boolean noRender;
    //TEMP DIAG (/voxymodels depth off|raw|ramp): blits the depth texture voxy
    //samples as its "vanilla scene depth" straight to the screen. Black = the
    //depth still holds the clear value (nothing was drawn there), which is
    //exactly the failure that made the LoD paint over loaded chunks. The debug
    //pass must run even with `render off`, so it is invoked separately from
    //renderFrame.
    public static volatile boolean debugDepth;
    public static volatile float debugDepthMode;
    private static final java.util.Set<String> onceLogged = new java.util.HashSet<>();
    private static boolean glFogLogged;
    private static long lastProjMismatchLog;

    private static void logOnce(String msg) {
        if (onceLogged.add(msg)) {
            Logger.info("VoxyLodRenderer: " + msg);
        }
    }

    public static void renderFrame(int sourceDepthTexture, float partialTicks) {
        final VoxyRenderSystem system = VoxyRenderSystem.ACTIVE;
        if (system == null) {
            logOnce("renderFrame: no ACTIVE system");
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) {
            return;
        }
        if (VoxyConfig.CONFIG != null && !VoxyConfig.CONFIG.isRenderingEnabled()) {
            logOnce("renderFrame: rendering disabled");
            return;
        }
        if (noRender) {
            return;
        }
        //A shader pack owns the frame's colour pipeline and the depth targets.
        //The LoD pass draws with its own shaders and cannot reproduce the pack's
        //fog, sky and lighting, and the framebuffer swap it needs is not visible
        //to Iris's texture table. So with a pack on the LoD pass is skipped
        //instead of painted over the pack's output (that mismatch read as black
        //terrain and flicker).
        if (com.voxybridge.client.core.util.IrisUtil.irisShaderPackEnabled()) {
            if (!com.voxybridge.client.core.util.IrisUtil.LOD_WITH_SHADERS) {
                logOnce("renderFrame: shader pack active, LoD pass disabled");
                return;
            }
            //Known broken combination. Drawing through a swapped framebuffer
            //while Iris owns the frame leaves Iris's final pass with a wrong
            //viewport (only a quarter of the screen gets the pack) and drops the
            //first-person hand. Kept only to test the plumbing.
            logOnce("renderFrame: WARNING experimental LoD under shader pack, frame will be broken");
        }
        if (sourceDepthTexture == 0) {
            logOnce("renderFrame: sourceDepth==0");
            return;
        }
        if (!frameLogged) {
            frameLogged = true;
            Logger.info("VoxyLodRenderer: renderFrame start");
        }

        //Camera matrices: projection comes from GL (Angelica maintains it),
        //but the GL modelview is useless on this stack (identity: Angelica
        //computes its view on CPU and never uploads it). Build the view
        //matrix ourselves with the exact vanilla convention:
        //view = RotX(pitch) * RotY(yaw + 180deg).
        //NOTE: NO eye translation. The voxy pipeline feeds camera-centred
        //positions (baseSectionPos/cameraSubPos in the SceneUniform) and post
        //multiplies T(-innerTranslation) at upload, so modelView must be
        //rotation-only like the reference (Sodium viewRotationMatrix). Adding
        //T(-eye) here double-shifts every vertex ~the camera offset and throws
        //all LOD geometry off the frustum. Tested vs captured GL matrix.
        Matrix4f projection;
        //World projection MUST come from the setupCameraTransform capture.
        //Live GL at renderWorld RETURN is a foreign fixed 70deg pass (the hand:
        //m11=1.4281 constant) while the user runs Quake Pro (fov:1.0 -> m11~
        //0.56-0.70); using live tilted/skewed every LoD onto the vanilla
        //chunks. The capture itself is debounced in captureCameraMatrices
        //against single-frame contaminants (water overlay/hand/GUI).
        if (haveCapturedMatrices) {
            projection = new Matrix4f(capturedProjection);
        } else {
            FloatBuffer projectionBuf = BufferUtils.createFloatBuffer(16);
            GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projectionBuf);
            projection = new Matrix4f(projectionBuf);
        }
        //TEMP DIAG: capture hook fires on EVERY setupCameraTransform (world,
        //hand, GUI, water overlay...). Live projection is now authoritative;
        //log when the capture disagrees (those were the frames that used to
        //zero all draws via a poisoned frustum).
        if (haveCapturedMatrices) {
            try {
                FloatBuffer liveBuf = BufferUtils.createFloatBuffer(16);
                GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, liveBuf);
                float dm00 = Math.abs(liveBuf.get(0) - capturedProjection.m00());
                float dm11 = Math.abs(liveBuf.get(5) - capturedProjection.m11());
                float base = Math.max(0.05f, Math.abs(capturedProjection.m00()));
                long nowPm = System.currentTimeMillis();
                if ((dm00 / base > 0.10f || dm11 / Math.max(0.05f, Math.abs(capturedProjection.m11())) > 0.10f)
                        && nowPm - lastProjMismatchLog > 5000) {
                    lastProjMismatchLog = nowPm;
                    Logger.info("VOXYPROJMISMATCH captured[m00=" + String.format("%.4f", capturedProjection.m00())
                            + ",m11=" + String.format("%.4f", capturedProjection.m11()) + "]"
                            + " live[m00=" + String.format("%.4f", liveBuf.get(0))
                            + ",m11=" + String.format("%.4f", liveBuf.get(5)) + "]");
                }
            } catch (Throwable ignored) {
            }
        }
        //The GL projection read here is the one the frame really uses (0.8033 at
        //70 FOV), with or without a pack. Take it, so a stale capture from some
        //other pass can never skew the LoD again.
        if (haveCapturedMatrices) {
            try {
                FloatBuffer liveProj = BufferUtils.createFloatBuffer(16);
                GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, liveProj);
                if (saneProjection(liveProj)) {
                    capturedProjection.set(liveProj);
                }
            } catch (Throwable ignored) {
            }
        }
        double camX = RenderManager.instance.renderPosX;
        double camY = RenderManager.instance.renderPosY;
        double camZ = RenderManager.instance.renderPosZ;
        //Vanilla's view is translated by the EYE position (feet + eye height),
        //not the feet position RenderManager reports.
        float partial = partialTicks;
        double eyeY = camY + eyeHeight(mc, partial);
        //LAG-COMPENSATION EXPERIMENT (Gemini #B): shift the LoD camera Y by
        //K frame-deltas to find/neutralise a whole-frame lag vs vanilla:
        //eyeYUsed = eyeY + (eyeY - prevEyeY) * lagK. K=0 default (off).
        //K=-1 means "previous frame aligns" (we lead); K=+1 extrapolates
        //forward (we lag). /voxymodels lagk <float>. If no K aligns the
        //seam, the drift is NOT frame lag (parallax/projection instead).
        double eyeYUsed = eyeY;
        if (!Double.isNaN(prevEyeY)) {
            eyeYUsed = eyeY + (eyeY - prevEyeY) * lagK;
        }
        prevEyeY = eyeY;
        Matrix4f modelView = viewMatrixForFrame(mc, partial);
        if (!matricesLogged) {
            matricesLogged = true;
            Logger.info("VOXYMAT proj=" + matString(toBuffer(projection)) + " mv=" + matString(toBuffer(modelView)));
        }

        FogParameters fog = readFog();

        //Wire vanilla's dynamic lightmap (16x16, updated per frame by vanilla)
        //into the LoD shaders. The DH port never set it, so the light sampler
        //stayed bound to texture 0 (black) and every LoD came out black.
        bindVanillaLightmap(mc);

        //Our raw GL calls bypass Angelica's state trackers: save everything
        //vanilla relies on and restore it afterwards (HUD/text/clouds die
        //without this), then re-sync the tracker beliefs.
        GlStateSaver saved = new GlStateSaver();
        try {
            //TEMP DIAG: the vanilla world pass leaves GL_FOG enabled (Angelica
            //fog); it must NOT apply to the LoD meshes. Log its params once and
            //keep it disabled for the whole voxy pass (GlStateSaver restores).
            if (!glFogLogged) {
                glFogLogged = true;
                try {
                    FloatBuffer fc = BufferUtils.createFloatBuffer(4);
                    GL11.glGetFloat(GL11.GL_FOG_COLOR, fc);
                    com.voxybridge.common.Logger.info("VOXYGLFOG enabled=" + GL11.glIsEnabled(GL11.GL_FOG)
                            + " mode=" + GL11.glGetInteger(GL11.GL_FOG_MODE)
                            + " start=" + GL11.glGetFloat(GL11.GL_FOG_START)
                            + " end=" + GL11.glGetFloat(GL11.GL_FOG_END));
                } catch (Throwable t) {
                    Logger.warn("VOXYGLFOG read failed: " + t);
                }
            }
            if (GL11.glIsEnabled(GL11.GL_FOG)) {
                GL11.glDisable(GL11.GL_FOG);
            }

            Viewport<?> viewport = system.setupViewport(projection, modelView, fog,
                    mc.displayWidth, mc.displayHeight, camX, eyeYUsed, camZ);
            if (viewport == null) {
                return;
            }
            //Y-TRACK DIAG (cheap text, diag-gated): does the LoD camera Y
            //track the eye smoothly during vertical flight, or stick/jump?
            //Smooth sawtooth of innerTransY + stepping sectionY = tracking OK.
            if (diagReadbacks) {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastCamLogMs > 500) {
                    lastCamLogMs = nowMs;
                    com.voxybridge.common.Logger.info("VOXYCAM eyeY="
                            + String.format("%.2f", eyeY) + " camY="
                            + String.format("%.2f", viewport.cameraY) + " secY=" + viewport.section.y
                            + " inTransY=" + String.format("%.2f", viewport.innerTranslation.y));
                }
            }

            int sourceColourTexture = mc.getFramebuffer() != null ? mc.getFramebuffer().framebufferTexture : 0;
            capturePreComposite(sourceDepthTexture);
            system.renderOpaque(viewport, sourceDepthTexture, sourceColourTexture);
            //TEMP DIAG (Gemini #1): explicit flush at the end of the voxy pass.
            //LoDs were only visible when a screenshot's glReadPixels forced a
            //pipeline sync; this forces the indirect-draw submission every frame.
            GL11.glFlush();
            //TEMP DIAG: once, dump the FINAL vanilla framebuffer colour (what the
            //screen shows, before HUD) so we can tell "LoD draws fog-grey" from
            //"LoD barely covers / never writes colour".
            dumpFinalFramebufferColour();
        } finally {
            saved.restore();
        }
    }

    private static FullscreenBlit depthDebugBlit;

    //Draws the captured depth over the whole screen so it can be eyeballed.
    //Never drawn through renderFrame: that returns early when the LoD pass is
    //disabled, and this diagnostic is most useful exactly then.
    public static void renderDepthDebug(int sourceDepthTexture) {
        if (!debugDepth || sourceDepthTexture == 0) {
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc.getFramebuffer() == null || mc.displayWidth <= 0 || mc.displayHeight <= 0) {
            return;
        }
        GlStateSaver saved = new GlStateSaver();
        try {
            if (depthDebugBlit == null) {
                depthDebugBlit = new FullscreenBlit(RenderProperties.getRenderProperties(),
                        "voxy:post/fullscreen2.vert", "voxy:post/debug_depth.frag");
            }
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mc.getFramebuffer().framebufferObject);
            GL11.glViewport(0, 0, mc.displayWidth, mc.displayHeight);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            depthDebugBlit.bind();
            //FullscreenBlit compiles its shader in the constructor; the program
            //is current here, so the untyped uniform location applies to it.
            GL20.glUniform1f(1, debugDepthMode);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, sourceDepthTexture);
            GL33.glBindSampler(0, 0);
            depthDebugBlit.blit();
            GL20.glUseProgram(0);
            GL11.glDepthMask(true);
        } catch (Throwable t) {
            Logger.warn("VOXYDEPTHDEBUG failed: " + t);
        } finally {
            saved.restore();
        }
    }

    //Exact vanilla 1.7.10 view ROTATION (verified against setupCameraTransform
    //bytecode + F3 yaw semantics): RotX(pitch) * RotY(yaw+180deg). No eye
    //translation (voxy camera centring handles that; see the comment above).
    //No bobbing/hurtcam (v1).
    //View matrix for the LoD pass: the camera rotation the vanilla world was
    //actually drawn with, captured at the end of EntityRenderer.
    //Why not buildViewMatrix(): vanilla's GL_MODELVIEW is
    //  bobTranslate * bobRotZ(+/-3deg) * bobRotX(up to 5deg) * hurtCamera
    //  * portal * T(-eye) * RotX(pitch) * RotY(yaw+180)
    //while buildViewMatrix() only reproduces the last two rotations. With
    //"View Bobbing" on, the missing roll/nod rotated the LoD against the chunks
    //by up to ~3-5deg, which at LoD ranges reads as the terrain slowly drifting
    //under the player - and it disappears exactly when bobbing is switched off.
    //The capture also carries honest third-person/zoom/hurt-camera rotations.
    //Only the rotation is taken: the pipeline feeds camera-centred positions and
    //applies its own section translation, so the eye translation must not be
    //baked in (the bob translation left behind is sub-block).
    private static Matrix4f viewMatrixForFrame(Minecraft mc, float partial) {
        if (haveCapturedMatrices) {
            Matrix4f mv = new Matrix4f(capturedModelView);
            mv.setTranslation(0.0f, 0.0f, 0.0f);
            if (isRotation(mv)) {
                if (!viewSourceLogged) {
                    viewSourceLogged = true;
                    Logger.info("VOXYVIEW source=captured roll=" + String.format("%.2f", Math.toDegrees(Math.atan2(mv.m10(), mv.m00()))) + "deg");
                }
                return mv;
            }
        }
        if (!viewSourceLogged) {
            viewSourceLogged = true;
            Logger.info("VOXYVIEW source=manual (no usable captured camera rotation)");
        }
        return buildViewMatrix(mc, partial);
    }

    private static boolean viewSourceLogged;

    //A captured view is only usable if its upper-left 3x3 is a rotation: unit
    //rows and determinant +1. Identity is rejected too - it means the capture
    //saw a raw/loaded-identity matrix and the hand-built view is strictly better.
    private static boolean isRotation(Matrix4f m) {
        final float eps = 0.02f;
        float r0 = (float) Math.sqrt(m.m00() * m.m00() + m.m01() * m.m01() + m.m02() * m.m02());
        float r1 = (float) Math.sqrt(m.m10() * m.m10() + m.m11() * m.m11() + m.m12() * m.m12());
        float r2 = (float) Math.sqrt(m.m20() * m.m20() + m.m21() * m.m21() + m.m22() * m.m22());
        if (Math.abs(r0 - 1f) > eps || Math.abs(r1 - 1f) > eps || Math.abs(r2 - 1f) > eps) {
            return false;
        }
        float det = m.m00() * (m.m11() * m.m22() - m.m12() * m.m21())
                  - m.m01() * (m.m10() * m.m22() - m.m12() * m.m20())
                  + m.m02() * (m.m10() * m.m21() - m.m11() * m.m20());
        if (Math.abs(det - 1f) > 0.05f) {
            return false;
        }
        return Math.abs(m.m00() - 1f) > 1e-4f || Math.abs(m.m11() - 1f) > 1e-4f || Math.abs(m.m22() - 1f) > 1e-4f;
    }

    private static Matrix4f buildViewMatrix(Minecraft mc, float partial) {
        float pitch = 0.0F;
        float yaw = 0.0F;
        if (mc.renderViewEntity != null) {
            net.minecraft.entity.Entity view = mc.renderViewEntity;
            pitch = view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partial;
            yaw = view.prevRotationYaw + (view.rotationYaw - view.prevRotationYaw) * partial;
        }
        float pitchRad = (float) Math.toRadians(pitch);
        float yawRad = (float) Math.toRadians(yaw + 180.0F);
        return new Matrix4f()
            .rotateX(pitchRad)
            .rotateY(yawRad);
    }

    private static boolean fbColourLogged;
    private static long fbColourLastDump;
    private static long lastCamLogMs;

    //TEMP DIAG (overlap): right before the voxy blob, remember what the vanilla
    //world drew and its depth, so after the blit we can count how much of the
    //vanilla chunk area got overwritten by LoD pixels ("лоды на чанках").
    private static java.nio.ByteBuffer preColour;
    private static java.nio.ByteBuffer preDepth;
    private static int preW, preH;

    private static void capturePreComposite(int sourceDepthTexture) {
        if (!diagReadbacks) {
            return;
        }
        try {
            final Minecraft mc = Minecraft.getMinecraft();
            if (mc.getFramebuffer() == null) {
                return;
            }
            long now = System.currentTimeMillis();
            if (fbColourLogged && now - fbColourLastDump < 2500) {
                return;
            }
            final int w = mc.getFramebuffer().framebufferWidth;
            final int h = mc.getFramebuffer().framebufferHeight;
            if (w <= 0 || h <= 0) {
                return;
            }
            preColour = BufferUtils.createByteBuffer(w * h * 4);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, mc.getFramebuffer().framebufferTexture);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, preColour);
            preDepth = BufferUtils.createByteBuffer(w * h * 4);
            if (sourceDepthTexture > 0) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, sourceDepthTexture);
                GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, preDepth);
            } else {
                java.util.Arrays.fill(preDepth.array(), (byte) 0xFF);
            }
            preW = w;
            preH = h;
        } catch (Throwable t) {
            com.voxybridge.common.Logger.warn("VOXYPRECAP failed: " + t);
        }
    }

    private static void dumpOverlap(java.nio.ByteBuffer after) {
        try {
            if (preColour == null || preDepth == null || preW <= 0) {
                return;
            }
            if (after.capacity() < (long) preW * preH * 4) {
                return;
            }
            long n = (long) preW * preH;
            long close = 0, wall = 0, beyond = 0;
            long chgClose = 0, chgWall = 0, chgBeyond = 0;
            double wallDepthSum = 0, wallDepthN = 0;
            for (long p = 0; p < n; p++) {
                int base = (int) p * 4;
                int depth = preDepth.getInt((int) p * 4);
                //See VoxyRenderSystem.dumpSourceDepth: a GL_UNSIGNED_INT depth
                //read is scaled to the full 32-bit range, so take the top 24 bits.
                float d = (depth >>> 8) / 16777215.0f;
                int bucket;
                if (d < 0.995f) {
                    bucket = 0;
                    close++;
                } else if (d < 0.9998f) {
                    bucket = 1;
                    wall++;
                    wallDepthSum += d;
                    wallDepthN++;
                } else {
                    bucket = 2;
                    beyond++;
                }
                int pr = preColour.get(base) & 0xFF, pg = preColour.get(base + 1) & 0xFF, pb = preColour.get(base + 2) & 0xFF;
                int ar = after.get(base) & 0xFF, ag = after.get(base + 1) & 0xFF, ab = after.get(base + 2) & 0xFF;
                boolean diff = Math.abs(pr - ar) > 24 || Math.abs(pg - ag) > 24 || Math.abs(pb - ab) > 24;
                if (diff) {
                    if (bucket == 0) {
                        chgClose++;
                    } else if (bucket == 1) {
                        chgWall++;
                    } else {
                        chgBeyond++;
                    }
                }
            }
            if (n > 0) {
                com.voxybridge.common.Logger.info("VOXYOVL close=" + (100.0 * close / n) + "%->chg" + (close > 0 ? 100.0 * chgClose / close : 0) + "%"
                        + " wall=" + (100.0 * wall / n) + "%->chg" + (wall > 0 ? 100.0 * chgWall / wall : 0) + "%"
                        + " beyond=" + (100.0 * beyond / n) + "%->chg" + (beyond > 0 ? 100.0 * chgBeyond / beyond : 0) + "%"
                        + " wallAvgDepth=" + (wallDepthN > 0 ? String.format("%.4f", wallDepthSum / wallDepthN) : "-"));
                //HARD EVIDENCE for "LoD over vanilla": close-range pixels where
                //vanilla had solid depth but the colour changed. chgClose>0 here
                //proves the composite put LoD on top of rendered chunks.
                if (chgClose > 0) {
                    StringBuilder samples = new StringBuilder();
                    int shown = 0;
                    for (long p = 0; p < n && shown < 8; p++) {
                        int base = (int) p * 4;
                        int depth = preDepth.getInt((int) p * 4);
                        float d = (depth >>> 8) / 16777215.0f;
                        if (d >= 0.995f) {
                            continue;
                        }
                        int pr = preColour.get(base) & 0xFF, pg = preColour.get(base + 1) & 0xFF, pb = preColour.get(base + 2) & 0xFF;
                        int ar = after.get(base) & 0xFF, ag = after.get(base + 1) & 0xFF, ab = after.get(base + 2) & 0xFF;
                        if (Math.abs(pr - ar) > 24 || Math.abs(pg - ag) > 24 || Math.abs(pb - ab) > 24) {
                            int x = (int) (p % preW);
                            int y = (int) (p / preW);
                            samples.append(" (").append(x).append(",").append(y).append(")d=")
                                .append(String.format("%.4f", d))
                                .append(" pre=").append(String.format("%02x%02x%02x", pr, pg, pb))
                                .append(" post=").append(String.format("%02x%02x%02x", ar, ag, ab));
                            shown++;
                        }
                    }
                    com.voxybridge.common.Logger.info("VOXYLEAK closeChg=" + chgClose + " samples:" + samples);
                }
            }
        } catch (Throwable t) {
            com.voxybridge.common.Logger.warn("VOXYOVL failed: " + t);
        }
    }

    private static void dumpFinalFramebufferColour() {
        if (!diagReadbacks) {
            return;
        }
        try {
            final Minecraft mc = Minecraft.getMinecraft();
            if (mc.getFramebuffer() == null) {
                return;
            }
            final int tex = mc.getFramebuffer().framebufferTexture;
            final int w = mc.getFramebuffer().framebufferWidth;
            final int h = mc.getFramebuffer().framebufferHeight;
            long now = System.currentTimeMillis();
            if (fbColourLogged) {
                if (now - fbColourLastDump < 2500) {
                    return;
                }
} else {
                fbColourLogged = true;
                fbColourLastDump = now;
            }
            java.nio.ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            long n = (long) w * h;
            double rSum = 0, gSum = 0, bSum = 0;
            long fogLike = 0;
            long lit = 0;
            for (long p = 0; p < n; p++) {
                int base = (int) p * 4;
                int r = buf.get(base) & 0xFF, g = buf.get(base + 1) & 0xFF, b = buf.get(base + 2) & 0xFF;
                rSum += r; gSum += g; bSum += b;
                if (Math.abs(r - 128) < 14 && Math.abs(g - 153) < 14 && Math.abs(b - 184) < 14) {
                    fogLike++;
                }
                if ((r + g + b) / 3 > 96) {
                    lit++;
                }
            }
            com.voxybridge.common.Logger.info("VOXYFB size=" + w + "x" + h
                    + " avg0x" + String.format("%02x%02x%02x", (int) (rSum / n), (int) (gSum / n), (int) (bSum / n))
                    + " fogLike=" + (100.0 * fogLike / n) + "%"
                    + " lit=" + (100.0 * lit / n) + "%");
            dumpOverlap(buf);
            fbColourLastDump = now;
        } catch (Throwable t) {
            com.voxybridge.common.Logger.warn("VOXYFB failed: " + t);
        }
    }

    private static float eyeHeight(Minecraft mc, float partial) {
        try {
            if (mc.renderViewEntity != null) {
                return mc.renderViewEntity.getEyeHeight();
            }
        } catch (Throwable ignored) {
        }
        return 1.62F;
    }

    private static java.lang.reflect.Field lightmapTextureField;

    private static void bindVanillaLightmap(Minecraft mc) {
        try {
            if (mc.entityRenderer == null) {
                return;
            }
            //lightmapTexture is private (and SRG-named at runtime): locate the
            //single DynamicTexture field on EntityRenderer by type, once.
            java.lang.reflect.Field f = lightmapTextureField;
            if (f == null) {
                for (java.lang.reflect.Field c : net.minecraft.client.renderer.EntityRenderer.class.getDeclaredFields()) {
                    if (net.minecraft.client.renderer.texture.DynamicTexture.class.isAssignableFrom(c.getType())) {
                        c.setAccessible(true);
                        f = c;
                        break;
                    }
                }
                lightmapTextureField = f;
                if (f == null) {
                    return;
                }
            }
            Object dynTex = f.get(mc.entityRenderer);
            if (dynTex instanceof net.minecraft.client.renderer.texture.DynamicTexture) {
                int id = ((net.minecraft.client.renderer.texture.DynamicTexture) dynTex).getGlTextureId();
                if (id > 0 && id != com.voxybridge.client.core.rendering.util.LightMapHelper.getLightmapTextureId()) {
                    com.voxybridge.client.core.rendering.util.LightMapHelper.setLightmapTextureId(id);
                }
            }
        } catch (Throwable t) {
            //Leave whatever was bound; lighting just stays as-is.
        }
    }

    //Debounce for the capture hook: trailing non-world passes (water
    //overlay/hand/GUI) intermittently overwrite the capture with a foreign
    //FOV. A jump >25% off the accepted value is stashed; only 3 consecutive
    //agreements promote it (real persistent FOV change). Smooth effects
    //(zoom, sprint kick) pass through; single-frame spikes get rejected.
    private static final Matrix4f pendingProjection = new Matrix4f();
    private static boolean havePendingProjection;
    private static int pendingProjectionStreak;
    private static long lastProjRejectLog;

    //Called from the setupCameraTransform RETURN mixin. Some passes call it
    //with degenerate parameters (fov/aspect 0 -> infinite projection); those
    //would explode every vertex into radial streaks, so only sane matrices
    //are accepted and the last good ones are kept.
    public static void captureCameraMatrices() {
        //Iris runs its shadow pass through the same camera setup with its own
        //(wide, orthographic) projection. Capturing that one poisons the LoD
        //frustum: with a pack on, cullF jumped to ~7000 of 7208 nodes and the
        //logged capture (m00=0.32) did not match the world projection (m00=0.80).
        if (com.voxybridge.client.core.util.IrisUtil.irisShadowActive()) {
            return;
        }
        //With a pack in use the GL matrix read below is useless: it alternates
        //between the world, shadow and hand passes (m00 seen from 0.21 to 17.4
        //in one run). Iris stores the world matrices it feeds to the pack, so
        //use those instead - the LoD then shares the pack's exact projection.
        //packSeenActive, not irisShaderPackEnabled(): this hook also runs in the
        //pack's shadow and hand passes, where the pack query reports false and
        //the GL read below then returns the shadow camera. That was the source
        //of the 0.21...17.4 values seen in the log.
        if (com.voxybridge.client.core.util.IrisUtil.packSeenActive
                && captureIrisMatrices()) {
            return;
        }
        try {
            FloatBuffer projectionBuf = BufferUtils.createFloatBuffer(16);
            GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, projectionBuf);
            FloatBuffer modelViewBuf = BufferUtils.createFloatBuffer(16);
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, modelViewBuf);
            if (!saneProjection(projectionBuf) || !saneMatrix(modelViewBuf)) {
                logOnce("rejected degenerate camera matrices, keeping last good");
                return;
            }
            if (haveCapturedMatrices) {
                float jump00 = Math.abs(projectionBuf.get(0) - capturedProjection.m00())
                        / Math.max(0.05f, Math.abs(capturedProjection.m00()));
                float jump11 = Math.abs(projectionBuf.get(5) - capturedProjection.m11())
                        / Math.max(0.05f, Math.abs(capturedProjection.m11()));
                if (jump00 > 0.25f || jump11 > 0.25f) {
                    boolean agrees = false;
                    if (havePendingProjection) {
                        float d00 = Math.abs(projectionBuf.get(0) - pendingProjection.m00())
                                / Math.max(0.05f, Math.abs(pendingProjection.m00()));
                        float d11 = Math.abs(projectionBuf.get(5) - pendingProjection.m11())
                                / Math.max(0.05f, Math.abs(pendingProjection.m11()));
                        agrees = d00 < 0.10f && d11 < 0.10f;
                    }
                    if (agrees) {
                        pendingProjectionStreak++;
                    } else {
                        pendingProjection.set(projectionBuf);
                        havePendingProjection = true;
                        pendingProjectionStreak = 1;
                    }
                    if (pendingProjectionStreak >= 3) {
                        capturedProjection.set(projectionBuf);
                        capturedModelView.set(modelViewBuf);
                        havePendingProjection = false;
                        pendingProjectionStreak = 0;
                    } else {
                        long now = System.currentTimeMillis();
                        if (now - lastProjRejectLog > 5000) {
                            lastProjRejectLog = now;
                            Logger.info("VOXYPROJREJECT jump00=" + String.format("%.2f", jump00)
                                    + " jump11=" + String.format("%.2f", jump11)
                                    + " new[m00=" + String.format("%.4f", projectionBuf.get(0))
                                    + ",m11=" + String.format("%.4f", projectionBuf.get(5)) + "]"
                                    + " kept[m00=" + String.format("%.4f", capturedProjection.m00())
                                    + ",m11=" + String.format("%.4f", capturedProjection.m11()) + "]"
                                    + " streak=" + pendingProjectionStreak);
                        }
                        return;
                    }
                } else {
                    havePendingProjection = false;
                    pendingProjectionStreak = 0;
                }
            }
            capturedProjection.set(projectionBuf);
            capturedModelView.set(modelViewBuf);
            //TEMP DIAG: is the vanilla GL modelview usable at this point? If
            //non-identity we can use it directly instead of the hand-built view;
            //if identity the manual matrix is required.
            if (capturedMvLogged < 2 && !isIdentity(modelViewBuf)) {
                capturedMvLogged++;
                Logger.info("VOXYMAT CAPTURED_MV=" + matString(modelViewBuf));
            }
            haveCapturedMatrices = true;
        } catch (Throwable t) {
            haveCapturedMatrices = false;
        }
    }

    private static java.lang.reflect.Method irisProjectionMethod;
    private static java.lang.reflect.Method irisModelViewMethod;
    private static Object irisStateInstance;
    private static boolean irisStateMissing;

    /** Copies Iris' world matrices into the captured slots. False if unavailable. */
    private static boolean captureIrisMatrices() {
        try {
            if (irisStateMissing) {
                return false;
            }
            if (irisStateInstance == null) {
                Class<?> cls = Class.forName("com.gtnewhorizons.angelica.rendering.RenderingState");
                irisStateInstance = cls.getField("INSTANCE").get(null);
                irisProjectionMethod = cls.getMethod("getProjectionBuffer");
                irisModelViewMethod = cls.getMethod("getModelViewBuffer");
            }
            FloatBuffer projection = (FloatBuffer) irisProjectionMethod.invoke(irisStateInstance);
            FloatBuffer modelView = (FloatBuffer) irisModelViewMethod.invoke(irisStateInstance);
            if (projection == null || modelView == null) {
                return false;
            }
            projection.rewind();
            modelView.rewind();
            if (!saneProjection(projection) || !saneMatrix(modelView)) {
                return false;
            }
            capturedProjection.set(projection);
            capturedModelView.set(modelView);
            //Iris stores the horizontal field of view without the aspect ratio;
            //equal m00/m11 means the aspect term is missing and has to be added
            //back, otherwise every vertex moves sideways.
            final Minecraft mc = Minecraft.getMinecraft();
            final float aspect = mc.displayHeight <= 0 ? 1.0f
                    : mc.displayWidth / (float) mc.displayHeight;
            float m00 = projection.get(0);
            float m11 = projection.get(5);
            if (aspect > 1.0f && Math.abs(Math.abs(m00) - Math.abs(m11)) < 1e-4f) {
                Logger.info("VOXYIRISPROJ aspect fix, m00 " + String.format("%.4f", m00)
                        + " -> " + String.format("%.4f", m00 / aspect));
                projection.put(0, m00 / aspect);
                capturedProjection.set(projection);
            }
            irisProjLogged++;
            if (irisProjLogged <= 2) {
                Logger.info("VOXYIRISPROJ captured[m00=" + String.format("%.4f", capturedProjection.m00())
                        + ",m11=" + String.format("%.4f", capturedProjection.m11()) + "]");
            }
            haveCapturedMatrices = true;
            return true;
        } catch (Throwable t) {
            irisStateMissing = true;
            Logger.info("Voxy Bridge: RenderingState matrices unavailable (" + t + ")");
            return false;
        }
    }

    private static int irisProjLogged;

    private static int capturedMvLogged;

    private static boolean isIdentity(FloatBuffer buf) {
        for (int i = 0; i < 16; i++) {
            float expect = (i % 5 == 0) ? 1.0f : 0.0f;
            if (Math.abs(buf.get(i) - expect) > 1e-4f) {
                return false;
            }
        }
        return true;
    }

    private static boolean saneMatrix(FloatBuffer buf) {
        for (int i = 0; i < 16; i++) {
            float v = buf.get(i);
            if (Float.isNaN(v) || Float.isInfinite(v) || v > 1e9f || v < -1e9f) {
                return false;
            }
        }
        return true;
    }

    private static boolean saneProjection(FloatBuffer buf) {
        if (!saneMatrix(buf)) {
            return false;
        }
        //Perspective projection: m00/m11 are 1/(tan*aspect) style focals.
        float f0 = Math.abs(buf.get(0));
        float f5 = Math.abs(buf.get(5));
        return f0 > 0.01f && f0 < 100f && f5 > 0.01f && f5 < 100f;
    }

    private static FloatBuffer toBuffer(Matrix4f mat) {
        FloatBuffer buf = BufferUtils.createFloatBuffer(16);
        mat.get(buf);
        return buf;
    }

    private static String matString(FloatBuffer buf) {
        StringBuilder sb = new StringBuilder(128);
        for (int i = 0; i < 16; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format("%.3f", buf.get(i)));
        }
        return sb.toString();
    }

    private static FogParameters readFog() {
        float renderDistance = Math.max(IBoundStore.getRenderDistanceBlocks(), 0.0F);
        //Read the fog state UNCONDITIONALLY. The old code gated on
        //glIsEnabled(GL_FOG), but this runs at renderWorld RETURN where the hand
        //pass has already disabled fog: the gate made every single frame take the
        //fallback below, so the LoD haze was pinned to a hardcoded day-sky colour
        //(0.5,0.6,0.72) and to renderDistance*0.8..renderDistance regardless of
        //the real fog - night, rain, crimson Nether sky and the End all kept a
        //bright blue LoD haze. The values persist in the GL state while fog is
        //disabled, so they are still the world pass' own range/colour (log:
        //VOXYGLFOG start=143.0 end=192.0 was read exactly this way).
        FloatBuffer colourBuf = BufferUtils.createFloatBuffer(4);
        GL11.glGetFloat(GL11.GL_FOG_COLOR, colourBuf);
        float start = GL11.glGetFloat(GL11.GL_FOG_START);
        float end = GL11.glGetFloat(GL11.GL_FOG_END);
        boolean sane = start >= 0.0F && end > 1.0F && end > start
                && colourBuf.get(0) >= 0.0F && colourBuf.get(1) >= 0.0F
                && colourBuf.get(2) >= 0.0F && colourBuf.get(3) > 0.0F;
        if (sane) {
            return new FogParameters(start, end,
                    colourBuf.get(0), colourBuf.get(1), colourBuf.get(2), colourBuf.get(3));
        }
        //Degenerate/never-set fog state (no world rendered yet): default sky
        //colour fade range just past the vanilla render distance.
        float fallbackEnd = renderDistance;
        float fallbackStart = renderDistance * 0.8F;
        if (renderDistance <= 0.0F) {
            fallbackStart = 128.0F;
            fallbackEnd = 256.0F;
        }
        logOnce("readFog: unusable GL fog state (start=" + start + " end=" + end
                + " colour=" + colourBuf.get(0) + "," + colourBuf.get(1) + "," + colourBuf.get(2)
                + ") - using defaults");
        return new FogParameters(fallbackStart, fallbackEnd, 0.5F, 0.6F, 0.72F, 1.0F);
    }

    //Where the single, unified fog starts: at the vanilla chunk wall, i.e. exactly
    //where the LoD becomes visible.
    public static float unifiedFogStart() {
        return Math.max(16.0f, VoxyRenderSystem.getVanillaRenderDistance());
    }

    //Where the LoD's own haze ends: its data horizon, so the far LoD melts into
    //the sky instead of stopping at a hard edge. Applied by the composite shader,
    //never by GL fixed-function fog.
    //Reconstructed view / axial distances for one stored depth sample, for the
    //VOXYBDEPTH verification log. Voxy's projection is diagonal in z, so the
    //inverse is closed form: ndc = -m22 + m32/D  =>  D = m32/(ndc + m22).
    //Returns a negative value when the sample is unusable.
    public static float axialDistanceFromDepth(float windowDepth, float m22, float m32, boolean ndcFix) {
        float ndc = ndcFix ? windowDepth * 2.0f - 1.0f : windowDepth;
        float denom = ndc + m22;
        if (denom > -1.0e-6f) {
            return -1.0f;
        }
        float distance = m32 / denom;
        return distance > 1.0f && distance < 1.0e6f ? distance : -1.0f;
    }

    public static float unifiedLodFogEnd() {
        float rd = Math.max(16.0f, VoxyRenderSystem.getVanillaRenderDistance());
        float horizon = 16.0f * 32.0f * Math.max(VoxyConfig.CONFIG.sectionRenderDistance, 4.0f) * 0.75f;
        return Math.max(rd + 256.0f, horizon);
    }

    //Where the *stretched vanilla* fog ends. Deliberately short and unrelated to
    //the LoD haze: everything the fixed-function fog still covers is inside the
    //loaded chunks (<= rd), so any end past the chunk wall is invisible on the
    //ground - but it is NOT free. Angelica's CloudRenderer only pushes its own
    //fog out when getFogEnd() < its cloud extent (~rd*64), i.e. it owns the
    //cloud fade-out; handing it a 6 km end would drop that push and leave a hard
    //cloud edge at the horizon. 2*rd stays well under the cloud extent while
    //keeping the fades in front of the player untouched (they live below rd).
    public static float unifiedVanillaFogEnd() {
        float rd = Math.max(16.0f, VoxyRenderSystem.getVanillaRenderDistance());
        return Math.max(rd * 2.0f, rd + 192.0f);
    }

    private static int unifiedFogLogged;

    //Rewrites the vanilla air-fog range in place; called from the setupFog hook
    //(see MixinEntityRenderer.voxy$unifyVanillaFog).
    //Detection is numeric on purpose: setupFog runs several times per frame and
    //MC shortens the range near the void, for the dense (Nether-style) fog and
    //for blindness. Only the normal air pair - START = 0.75 * END and
    //END = renderDistanceChunks*16 - is stretched; every other branch keeps
    //MC's own values.
    public static void stretchVanillaFog() {
        if (!unifiedVanillaFog) {
            return;
        }
        //With a pack on, the fog range is the pack's business: its shaders set
        //their own fog from the same GL state, and rewriting the range here
        //fights them.
        if (com.voxybridge.client.core.util.IrisUtil.irisShaderPackEnabled()) {
            return;
        }
        float rd = VoxyRenderSystem.getVanillaRenderDistance();
        if (rd <= 0.0f) {
            return;
        }
        try {
            if (GL11.glGetInteger(GL11.GL_FOG_MODE) != GL11.GL_LINEAR) {
                return;
            }
            float start = GL11.glGetFloat(GL11.GL_FOG_START);
            float end = GL11.glGetFloat(GL11.GL_FOG_END);
            if (Math.abs(end - rd) > 8.0f || Math.abs(start - end * 0.75f) > 0.06f * rd + 2.0f) {
                return;
            }
            float newStart = unifiedFogStart();
            float newEnd = unifiedVanillaFogEnd();
            if (newEnd <= newStart + 16.0f) {
                return;
            }
            boolean tracked = setFogRange(newStart, newEnd);
            if (unifiedFogLogged == 0) {
                unifiedFogLogged = 1;
                Logger.info("VOXYUNIFIEDFOG vanillaStart=" + start + " vanillaEnd=" + end
                        + " -> start=" + newStart + " end=" + newEnd + " rd=" + rd
                        + " viaAngelicaTracker=" + tracked);
            }
        } catch (Throwable t) {
            logOnce("stretchVanillaFog failed: " + t);
        }
    }

    //Routes the fog writes through Angelica's GLStateManager when it is on the
    //classpath (see AngelicaBridge): Celeritas feeds its chunk shaders from that
    //tracked fog state and uses getFogEnd() as the fog cutoff it culls with, so a
    //raw GL11 call would change the fixed-function fog (entities, particles,
    //clouds) while the chunks kept the old wall.
    private static boolean setFogRange(float start, float end) {
        return com.voxybridge.bridge.AngelicaBridge.setFogRange(start, end);
    }
}