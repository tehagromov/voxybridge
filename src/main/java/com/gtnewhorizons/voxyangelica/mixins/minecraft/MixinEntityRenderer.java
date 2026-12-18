package com.gtnewhorizons.voxyangelica.mixins.minecraft;

import com.gtnewhorizons.voxyangelica.client.core.util.VoxyRenderSystem;
import com.gtnewhorizons.voxyangelica.client.render.VoxyLodRenderer;
import com.gtnewhorizons.voxyangelica.client.render.VoxyWorldFrameBuffer;
import com.gtnewhorizons.voxyangelica.client.render.VoxyWorldFrameBufferBridge;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

//Substitutes a framebuffer that carries a real depth *texture* for the vanilla
//world render, so voxy can sample the vanilla scene depth for its stencil-depth
//masking, then blits the result back into the vanilla framebuffer unchanged.
//NB: mc is obtained via Minecraft.getMinecraft() rather than @Shadow because the
//refmap generator does not emit a mapping for EntityRenderer#mc, which makes the
//shadow unresolvable on the obfuscated (SRG) runtime.
@SideOnly(Side.CLIENT)
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRenderer {
    //Captures the fresh camera matrices right after vanilla sets them up.
    //renderWorld HEAD is too early (identity) and RETURN is too late
    //(modelview already reset), so neither sees a usable camera.
    //Only the world passes (pass 0, and 1 for the anaglyph field) are captured:
    //they are the ones carrying setupViewBobbing + hurtCamera + orientCamera.
    //The first-person hand builds its own projection/modelview in renderHand, and
    //letting that one through poisons both the projection (fixed 70deg fov) and
    //the view rotation for the frames that follow.
    @Inject(method = "setupCameraTransform", at = @At("RETURN"), require = 1)
    private void voxy$captureCameraMatrices(float partialTicks, int pass, CallbackInfo ci) {
        if (pass == 0) {
            VoxyLodRenderer.captureCameraMatrices();
        }
    }

    @Inject(method = "renderWorld", at = @At("HEAD"), require = 1)
    private void voxy$swapInDepthFramebuffer(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null) {
            return;
        }
        //With an Iris shader pack the world renders into Iris's own gbuffer
        //targets; swapping mc.framebuffer would break Iris. The LoD is drawn
        //directly into Iris's bound target after the opaque chunk pass instead.
        if (com.gtnewhorizons.voxyangelica.client.core.util.IrisUtil.irisShaderPackEnabled()) {
            return;
        }
        final VoxyWorldFrameBuffer framebuffer = VoxyWorldFrameBufferBridge.swapIn(mc);
        if (framebuffer != null) {
            ((MinecraftAccessor) mc).voxy$setFramebuffer(framebuffer);
        }
    }

    //Snapshots the world depth one step before vanilla wipes it.
    //renderWorld runs `GL11.glClear(GL_DEPTH_BUFFER_BIT)` immediately before
    //renderHand, so the RETURN hook further down only ever sees sky + hand in the
    //swapped framebuffer's depth attachment. Losing the terrain depth there
    //defeated both the stencil mask and the final composite's depth test against
    //the vanilla chunks (the LoD was painted straight over loaded chunks and
    //caves, showing cave geometry through the surface).
    //Anchored on glClear rather than the Forge first-person-hand hook: the
    //bytecode of func_78471_a has exactly two glClear(I)V calls (offset 290 =
    //COLOR|DEPTH at frame start, offset 1385 = DEPTH right before func_78476_b),
    //so ordinal 1 is the hand clear in both the unpatched and the Forge-patched
    //jar. The lwjgl target needs no refmap entry, unlike a Minecraft-owned one.
    @Inject(method = "renderWorld",
            at = @At(value = "INVOKE",
                     target = "Lorg/lwjgl/opengl/GL11;glClear(I)V", ordinal = 1),
            require = 1)
    private void voxy$captureWorldDepthBeforeHandClear(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        VoxyWorldFrameBufferBridge.captureWorldDepth();
    }

    //Above the cloud layer vanilla draws the clouds AFTER the terrain, so their
    //depth lands in the same buffer the LoD stencil mask is built from. A binary
    //mask can only mark those pixels as blocked, which cuts cloud-shaped holes
    //through the LoD terrain even where the LoD is nearer than the cloud. The mask
    //snapshot is therefore taken before the cloud pass, and a second,
    //cloud-inclusive snapshot is kept for the composite's per-pixel depth test.
    //Below the cloud layer vanilla draws clouds *before* the terrain (the other
    //call site), where the terrain snapshot is already cloud-free, so this hook
    //stays out of that case.
    @Inject(method = "renderCloudsCheck", at = @At("HEAD"), require = 1)
    private void voxy$captureMaskDepthBeforeClouds(net.minecraft.client.renderer.RenderGlobal renderGlobal,
                                                   float partialTicks, CallbackInfo ci) {
        final Minecraft mc = Minecraft.getMinecraft();
        final net.minecraft.entity.Entity view = mc == null ? null : mc.renderViewEntity;
        if (view == null || view.posY < 128.0D) {
            return;
        }
        VoxyWorldFrameBufferBridge.captureMaskDepthBeforeClouds();
    }

    @Inject(method = "renderCloudsCheck", at = @At("RETURN"), require = 1)
    private void voxy$captureSceneDepthAfterClouds(net.minecraft.client.renderer.RenderGlobal renderGlobal,
                                                   float partialTicks, CallbackInfo ci) {
        VoxyWorldFrameBufferBridge.captureSceneDepthAfterClouds();
    }

    @Inject(method = "setupFog", at = @At("HEAD"), cancellable = true, require = 1)
    private void voxy$killVanillaFog(int fogMode, float partialTicks,
        org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        //TEMP diagnostics: removes the vanilla distance fog so chunk edges
        //stay visible (toggled by /voxymodels nofog). setupFog re-runs every
        //frame, so cancelling it keeps GL fog off the vanilla world render.
        //Prefer the non-cancelling unification below: cancelling also drops the
        //fog *colour* the rest of the frame (sky, entities, Angelica's chunk
        //shaders) keeps its own settings from.
        if (VoxyLodRenderer.noVanillaFog) {
            ci.cancel();
        }
    }

    //Runs after vanilla has written the normal air fog (GL_FOG_START = 0.75 *
    //farPlaneDistance, GL_FOG_END = farPlaneDistance = renderDistanceChunks*16,
    //i.e. 144..192 at RD12) and stretches that range out to the LoD's own haze
    //range. Without it the vanilla chunks saturate to the sky colour exactly where
    //they end and the LoD only begins beyond that point, so the seam is a ring of
    //solid fog colour with neither chunks nor LoD in it (the "hard fog at the
    //chunk/LoD boundary"). The hook fires on every setupFog call - sky (-1), hand
    //(1) and terrain (0) - so the detection inside stretchVanillaFog matches only
    //the normal air pair and leaves the void/dense/blindness ranges to MC.
    @Inject(method = "setupFog", at = @At("RETURN"), require = 1)
    private void voxy$unifyVanillaFog(int fogMode, float partialTicks, CallbackInfo ci) {
        VoxyLodRenderer.stretchVanillaFog();
    }

    //Iris shader pack active: draw the LoD right after the opaque chunk pass,
    //while Iris's gbuffer framebuffer (colour + depth) is still bound. Irix
    //post-processing then composites the LoD together with the world.
    @Inject(method = "renderWorld",
            at = @At(value = "INVOKE",
                     target = "Lnet/minecraft/client/renderer/RenderGlobal;sortAndRender(Lnet/minecraft/entity/EntityLivingBase;ID)I",
                     ordinal = 0, shift = At.Shift.AFTER), require = 1)
    private void voxy$renderIrisLod(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        if (com.gtnewhorizons.voxyangelica.client.core.util.IrisUtil.irisShaderPackEnabled()) {
            VoxyLodRenderer.renderFrameIris(partialTicks);
        }
    }

    @Inject(method = "renderWorld", at = @At("RETURN"), require = 1)
    private void voxy$restoreVanillaFramebuffer(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        if (com.gtnewhorizons.voxyangelica.client.core.util.IrisUtil.irisShaderPackEnabled()) {
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        //Capture the freshly-rendered vanilla depth before the swap-target is
        //restored, then draw the voxy LOD on top of the re-blitted scene
        final int sourceDepth = VoxyRenderSystem.getActiveWorldDepthTextureId();
        final Framebuffer vanilla = VoxyWorldFrameBufferBridge.restoreBlitBack();
        if (vanilla != null) {
            ((MinecraftAccessor) mc).voxy$setFramebuffer(vanilla);
        }
        if (sourceDepth != 0) {
            VoxyLodRenderer.renderFrame(sourceDepth, partialTicks);
            //TEMP DIAG (/voxymodels depth off|raw|ramp): drawn separately so it
            //still works with the LoD pass killed via /voxymodels render off.
            VoxyLodRenderer.renderDepthDebug(sourceDepth);
        }
    }
}