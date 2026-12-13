package com.voxybridge.client.render;

import com.voxybridge.client.core.util.VoxyRenderSystem;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

@SideOnly(Side.CLIENT)
public final class VoxyWorldFrameBufferBridge {
    private static VoxyWorldFrameBuffer current;
    private static Framebuffer previous;
    //GL state across the swap (vanilla world renders into OUR framebuffer with
    //raw binds + a blit that bypass Angelica's trackers). Without save/restore
    //here the hand/HUD passes after us inherit desynced tracker beliefs and
    //the hand goes solid black - even with the LoD pass killed via noRender,
    //because the swap itself still runs.
    private static GlStateSaver frameSaver;

    private VoxyWorldFrameBufferBridge() {}

    //Sized to the framebuffer the vanilla renderer would have used, so the blit
    //back is a clean 1:1 copy.
    public static VoxyWorldFrameBuffer getOrCreate(Minecraft mc) {
        final int width = mc.displayWidth;
        final int height = mc.displayHeight;
        if (width <= 0 || height <= 0) {
            return null;
        }
        if (current == null) {
            com.voxybridge.common.Logger.info("VOXYRESIZE bridge create " + width + "x" + height);
            return current = new VoxyWorldFrameBuffer(width, height);
        }
        if (current.framebufferWidth != width || current.framebufferHeight != height) {
            com.voxybridge.common.Logger.info("VOXYRESIZE bridge " + current.framebufferWidth + "x" + current.framebufferHeight + " -> " + width + "x" + height);
            current.deleteFramebuffer();
            current = new VoxyWorldFrameBuffer(width, height);
        }
        return current;
    }

    //Swaps the render target for the vanilla renderWorld call and makes the
    //fresh depth texture available to the voxy rendering. Returns the swapped
    //target so the caller can push it into mc.framebuffer, or null to keep the
    //vanilla render target untouched.
    private static boolean swapNullLogged;

    public static VoxyWorldFrameBuffer swapIn(Minecraft mc) {
        //With a shader pack on, Iris owns the render targets and asks its own
        //texture table for the world framebuffer's depth attachment. Our swapped
        //framebuffer creates that texture with raw GL, so Iris does not know it,
        //getInfo() returns null and prepareRenderTargets throws NPE. The LoD is
        //disabled under packs anyway, so the swap has no purpose there.
        if (com.voxybridge.client.core.util.IrisUtil.irisShaderPackEnabled()
                && !com.voxybridge.client.core.util.IrisUtil.LOD_WITH_SHADERS) {
            logSwapNull("shader pack active");
            return null;
        }
        if (!VoxyRenderSystem.isWorldDepthCaptureRequested() || !OpenGlHelper.isFramebufferEnabled()) {
            logSwapNull("capture=" + VoxyRenderSystem.isWorldDepthCaptureRequested()
                + " fboEnabled=" + OpenGlHelper.isFramebufferEnabled());
            return null;
        }
        final Framebuffer vanilla = mc.getFramebuffer();
        if (vanilla == null) {
            logSwapNull("vanillaFb=null");
            return null;
        }
        final VoxyWorldFrameBuffer fb = getOrCreate(mc);
        if (fb == null || fb.framebufferObject < 0) {
            logSwapNull("voxyFb=" + (fb == null ? "null" : ("fbo=" + fb.framebufferObject)));
            return null;
        }
        try {
            frameSaver = new GlStateSaver();
        } catch (Throwable t) {
            frameSaver = null;
        }
        previous = vanilla;
        sceneCapturedThisFrame = false;
        cloudPassMaskCaptured = false;
        fb.bindFramebuffer(true);
        VoxyRenderSystem.setActiveWorldDepthTexture(fb.getDepthTextureId(), fb.framebufferWidth, fb.framebufferHeight);
        return fb;
    }



    private static boolean sceneCapturedThisFrame;
    private static boolean cloudPassMaskCaptured;

    //Above the cloud layer vanilla draws the clouds AFTER the terrain, so their
    //depth lands in the very buffer the LoD mask is built from. Snapshotting the
    //mask before that pass keeps it terrain-only: a binary mask can only mark
    //cloud pixels as "blocked", which cuts cloud-shaped holes through the LoD
    //terrain even where the LoD is nearer than the cloud.
    public static void captureMaskDepthBeforeClouds() {
        final VoxyWorldFrameBuffer fb = current;
        if (fb == null || fb.savedDepthObject <= 0) {
            return;
        }
        fb.captureDepthToSaved();
        VoxyRenderSystem.setActiveWorldDepthTexture(fb.savedDepthBuffer,
                fb.framebufferWidth, fb.framebufferHeight);
        cloudPassMaskCaptured = true;
    }

    //Right after the clouds: stash the cloud-inclusive depth for the composite's
    //per-pixel occlusion test and put the terrain-only depth back, so nothing else
    //in the frame sees clouds as solid ground.
    public static void captureSceneDepthAfterClouds() {
        final VoxyWorldFrameBuffer fb = current;
        if (!cloudPassMaskCaptured || fb == null || fb.sceneDepthObject <= 0) {
            return;
        }
        fb.captureSceneDepthAndRestoreTerrain();
        sceneCapturedThisFrame = true;
        VoxyRenderSystem.setSceneWorldDepthTexture(fb.sceneDepthBuffer,
                fb.framebufferWidth, fb.framebufferHeight);
    }

    //Snapshots the vanilla world depth out of the swapped framebuffer and
    //repoints the voxy depth source at the snapshot. Called from the render-loop
    //mixin at the depth-only glClear ahead of renderHand (see MixinEntityRenderer),
    //i.e. one step *before* vanilla wipes the depth buffer - which otherwise
    //leaves the swapped framebuffer holding only sky + hand by the time the
    //renderWorld RETURN hook runs. Both consumers of the source depth (the
    //stencil mask and the final composite's depth test against the vanilla
    //chunks) are useless without the terrain in it.
    private static boolean captureBailLogged;

    public static void captureWorldDepth() {
        final VoxyWorldFrameBuffer fb = current;
        //The precondition that actually matters is that the swapped target is the
        //one currently being drawn into: the world render must have reached the
        //point where the terrain depth is complete and our framebuffer is still
        //bound. Trusting a swap/restore bookkeeping flag instead hid real capture
        //failures behind a silent early return.
        final int bound = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (fb == null || fb.framebufferObject <= 0 || fb.savedDepthObject <= 0
                || bound != fb.framebufferObject) {
            if (!captureBailLogged) {
                captureBailLogged = true;
                com.voxybridge.common.Logger.info("VOXYDEPTHCAP skipped"
                        + " fb=" + (fb == null ? "null" : "ok")
                        + " fbo=" + (fb == null ? -1 : fb.framebufferObject)
                        + " savedFbo=" + (fb == null ? -1 : fb.savedDepthObject)
                        + " boundDrawFbo=" + bound);
            }
            return;
        }
        if (!cloudPassMaskCaptured) {
            //Below the cloud layer this is the only capture point: vanilla draws
            //clouds before the terrain there, so whatever they wrote that terrain
            //did not cover is already in this snapshot.
            fb.captureDepthToSaved();
            VoxyRenderSystem.setActiveWorldDepthTexture(fb.savedDepthBuffer,
                    fb.framebufferWidth, fb.framebufferHeight);
        }
        if (!sceneCapturedThisFrame) {
            //No separate post-cloud snapshot on this frame, so the same texture
            //doubles as the scene depth for the composite.
            sceneCapturedThisFrame = true;
            VoxyRenderSystem.setSceneWorldDepthTexture(fb.savedDepthBuffer,
                    fb.framebufferWidth, fb.framebufferHeight);
        }
    }

    //Depth texture of the swapped world framebuffer as it stands *after* the
    //vanilla hand pass: the clear value everywhere except the held item. The LoD
    //composite tests its fragments against the pre-clear terrain snapshot (so the
    //chunks occlude the LoD), which by definition has no hand in it - without
    //also consulting this texture the LoD is drawn straight over the player's own
    //arm.
    public static int getLiveWorldDepthTextureId() {
        final VoxyWorldFrameBuffer fb = current;
        return fb == null ? 0 : fb.getDepthTextureId();
    }

    //Blits the swapped render target back into the vanilla framebuffer and
    //restores it as the active draw target. Returns the vanilla framebuffer so
    //the caller can push it back into mc.framebuffer.
    public static Framebuffer restoreBlitBack() {
        final VoxyWorldFrameBuffer src = current;
        final Framebuffer dst = previous;
        previous = null;
        VoxyRenderSystem.clearActiveWorldDepthTexture();
        //NOTE: the scene-depth id is deliberately NOT cleared here. The LoD
        //composite runs right after this method, and it samples that texture for
        //its per-pixel occlusion test; clearing it here left unit 8 unbound, the
        //sampler returned 0.0, "0 is nearer than any LoD fragment" discarded every
        //pixel and the whole LoD vanished. It is refreshed at every capture and by
        //swapIn().
        try {
            if (src == null || dst == null || src.framebufferObject < 0 || dst.framebufferObject < 0) {
                if (dst != null) {
                    dst.bindFramebuffer(true);
                }
                return dst;
            }
            blit(src, dst);
            dst.bindFramebuffer(true);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(true);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            return dst;
        } finally {
            if (frameSaver != null) {
                try {
                    frameSaver.restore();
                } catch (Throwable ignored) {
                }
                frameSaver = null;
            }
        }
    }

    public static void free() {
        if (current != null) {
            current.deleteFramebuffer();
            current = null;
        }
        previous = null;
        frameSaver = null;
        VoxyRenderSystem.clearActiveWorldDepthTexture();
        VoxyRenderSystem.clearSceneWorldDepthTexture();
    }

    private static void logSwapNull(String reason) {
        if (!swapNullLogged) {
            swapNullLogged = true;
            com.voxybridge.common.Logger.info("VoxyWorldFrameBufferBridge: swapIn null (" + reason + ")");
        }
    }

    private static void blit(Framebuffer src, Framebuffer dst) {
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, src.framebufferObject);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dst.framebufferObject);
        GL30.glBlitFramebuffer(0, 0, src.framebufferWidth, src.framebufferHeight, 0, 0,
                dst.framebufferWidth, dst.framebufferHeight, GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT,
                GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, dst.framebufferObject);
    }
}