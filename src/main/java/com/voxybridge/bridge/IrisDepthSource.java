package com.voxybridge.bridge;

import com.voxybridge.common.Logger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;

import java.lang.reflect.Field;

/**
 * Reads the depth texture Iris attaches to the vanilla framebuffer.
 *
 * <p>With a shader pack in use, Iris creates the world depth as a texture inside
 * {@code Framebuffer.createFramebuffer} and keeps its id in the mixin field
 * {@code iris$depthTextureId}. That texture holds the scene depth of the frame,
 * so it can serve as the LoD occlusion source without this mod swapping the
 * render target at all - the swap is what breaks Iris' final pass.
 *
 * <p>Reflective on purpose: the field only exists when Angelica is installed.
 */
public final class IrisDepthSource {

    private static Field depthTextureField;
    private static boolean resolved;
    private static boolean failureLogged;

    private IrisDepthSource() {}

    /** Depth texture id of the current world framebuffer, or 0. */
    public static int worldDepthTexture() {
        final Minecraft mc = Minecraft.getMinecraft();
        final Framebuffer framebuffer = mc == null ? null : mc.getFramebuffer();
        if (framebuffer == null) {
            return 0;
        }
        if (!resolved) {
            resolved = true;
            try {
                depthTextureField = Framebuffer.class.getDeclaredField("iris$depthTextureId");
            } catch (Throwable t) {
                depthTextureField = null;
                if (!failureLogged) {
                    failureLogged = true;
                    Logger.info("Voxy Bridge: no iris$depthTextureId field, pack depth unavailable");
                }
            }
        }
        if (depthTextureField == null) {
            return 0;
        }
        try {
            final int id = depthTextureField.getInt(framebuffer);
            return id > 0 ? id : 0;
        } catch (Throwable t) {
            return 0;
        }
    }
}
