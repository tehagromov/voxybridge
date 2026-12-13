package com.voxybridge.client.core.util;

import com.voxybridge.client.core.rendering.Viewport;
import org.lwjgl.opengl.GL33;

import java.lang.reflect.Method;

/**
 * Shader pack awareness for the LoD pass.
 *
 * <p>Angelica carries the Iris backport, so a player can run a GLSL shader pack.
 * A pack owns the frame's fog, sky and lighting, and it leaves its own sampler
 * state behind. The LoD pass draws with its own pipeline and used to ignore all
 * of that, which showed up as black terrain and flicker.
 *
 * <p>Everything here is reflective: Angelica and Iris are optional at runtime and
 * this mod does not link against them at compile time.
 */
public class IrisUtil {

    /** Kept for source compatibility with the MC-agnostic scaffold. */
    public record CapturedViewportParameters(Object matrices, Object parameters, int width, int height,
                                             double x, double y, double z) {
        public Viewport<?> apply(VoxyRenderSystem vrs) {
            throw new UnsupportedOperationException("Iris viewport capture is not ported");
        }
    }

    public static boolean USED_IRIS_VIEWPORT = false;
    public static CapturedViewportParameters CAPTURED_VIEWPORT_PARAMETERS = null;

    private static final Class<?> SHADER_PACKS;
    private static final Method SHADER_PACKS_IN_USE;
    private static final Class<?> IRIS_API;
    private static final Method IRIS_API_GET_INSTANCE;
    private static final Method IRIS_API_PACK_IN_USE;
    private static final Method IRIS_API_SHADOW_PASS;

    public static final boolean IRIS_INSTALLED;
    public static final boolean SHADER_SUPPORT;

    /**
     * Draw the LoD while a pack is active.
     *
     * <p>Off by default: the LoD pass needs the depth framebuffer swap, and while
     * that swap is now Iris-safe (the pack's own depth texture is reused) the LoD
     * is still shaded by its own shaders, so colours, fog and shadows do not
     * match the pack. Turn on with {@code -Dvoxybridge.lodWithShaders=true} to
     * test the pipeline.
     */
    public static final boolean LOD_WITH_SHADERS =
            Boolean.getBoolean("voxybridge.lodWithShaders");

    static {
        Class<?> packs = null;
        Method packsInUse = null;
        try {
            packs = Class.forName("com.gtnewhorizons.angelica.api.shaders.ShaderPacks");
            packsInUse = packs.getMethod("isInUse");
        } catch (Throwable ignored) {
            packs = null;
            packsInUse = null;
        }
        SHADER_PACKS = packs;
        SHADER_PACKS_IN_USE = packsInUse;

        Class<?> api = null;
        Method getInstance = null;
        Method packInUse = null;
        Method shadowPass = null;
        try {
            api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            getInstance = api.getMethod("getInstance");
            packInUse = api.getMethod("isShaderPackInUse");
            shadowPass = api.getMethod("isRenderingShadowPass");
        } catch (Throwable ignored) {
            api = null;
            getInstance = null;
            packInUse = null;
            shadowPass = null;
        }
        IRIS_API = api;
        IRIS_API_GET_INSTANCE = getInstance;
        IRIS_API_PACK_IN_USE = packInUse;
        IRIS_API_SHADOW_PASS = shadowPass;

        IRIS_INSTALLED = IRIS_API != null || SHADER_PACKS != null;
        SHADER_SUPPORT = IRIS_INSTALLED;
    }

    /** True while a shader pack is doing the frame. */
    /**
     * Set while a pack is in use, for call sites that run outside the world pass
     * (shadow and hand passes), where the pack query reports false even though a
     * pack is on.
     */
    public static volatile boolean packSeenActive;

    public static boolean irisShaderPackEnabled() {
        final boolean active = queryShaderPackInUse();
        if (active) {
            packSeenActive = true;
        }
        return active;
    }

    private static boolean queryShaderPackInUse() {
        if (SHADER_PACKS_IN_USE != null) {
            try {
                return (Boolean) SHADER_PACKS_IN_USE.invoke(null);
            } catch (Throwable ignored) {
            }
        }
        if (IRIS_API_PACK_IN_USE != null) {
            try {
                Object instance = IRIS_API_GET_INSTANCE.invoke(null);
                return instance != null && (Boolean) IRIS_API_PACK_IN_USE.invoke(instance);
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** True inside the pack's shadow pass, where the LoD must not draw. */
    public static boolean irisShadowActive() {
        if (IRIS_API_SHADOW_PASS == null) {
            return false;
        }
        try {
            Object instance = IRIS_API_GET_INSTANCE.invoke(null);
            return instance != null && (Boolean) IRIS_API_SHADOW_PASS.invoke(instance);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** A pack is active, so it is also enabled in the config behind it. */
    public static boolean irisShadersEnabledInConfig() {
        return irisShaderPackEnabled();
    }

    /**
     * Clears the sampler objects of the first texture units.
     *
     * <p>A pack binds sampler objects to units to control filtering and wrap
     * modes. Those samplers belong to the pack's textures; leaving them bound
     * while the LoD pass uses the same units made our textures sample with the
     * pack's settings (or with an unbound texture) and produced black or
     * flickering LoD.
     */
    public static void clearIrisSamplers() {
        for (int unit = 0; unit < 8; unit++) {
            GL33.glBindSampler(unit, 0);
        }
    }

    public static void reload() {
        //Nothing to reload: state is read from Angelica/Iris on every frame.
    }

    public static void disableIrisShaders() {
        //Changing another mod's config from here would be surprising; the LoD
        //side switch is VoxyConfig.lodUnderShaderPacks instead.
    }
}
