package com.gtnewhorizons.voxyangelica.client.core.util;

import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;

public class IrisUtil {

    public record CapturedViewportParameters(Object matrices, Object parameters, int width, int height, double x, double y, double z) {
        public Viewport<?> apply(VoxyRenderSystem vrs) {
            throw new UnsupportedOperationException("Iris not available in MC-agnostic build");
        }
    }

    public static boolean USED_IRIS_VIEWPORT = false;
    public static CapturedViewportParameters CAPTURED_VIEWPORT_PARAMETERS = null;

    public static final boolean IRIS_INSTALLED = false;
    public static final boolean SHADER_SUPPORT = false;

    private static Class<?> irisClass;
    private static java.lang.reflect.Method getPipelineManagerNullable;
    private static java.lang.reflect.Method getPipelineNullable;
    private static boolean loggedState;
    private static boolean lastState;

    private static boolean irisShadowActive0() {
        return false;
    }

    public static boolean irisShadowActive() {
        return false;
    }

    public static void clearIrisSamplers() {
    }

    public static void reload() {
    }

    private static void reload0() {
    }

    private static void clearIrisSamplers0() {
    }

    private static boolean irisShaderPackEnabled0() {
        return false;
    }

    //True when Angelica's Iris is running a shader pack (deferred pipeline).
    //With shaders off Iris uses the fixed-function pipeline, so checking the
    //pipeline class tells a real pack apart from the no-shader path.
    public static boolean irisShaderPackEnabled() {
        try {
            if (irisClass == null) {
                irisClass = Class.forName("net.coderbot.iris.Iris");
                getPipelineManagerNullable = irisClass.getMethod("getPipelineManagerNullable");
            }
            Object mgr = getPipelineManagerNullable.invoke(null);
            if (mgr == null) {
                return false;
            }
            if (getPipelineNullable == null) {
                getPipelineNullable = mgr.getClass().getMethod("getPipelineNullable");
            }
            Object pipe = getPipelineNullable.invoke(mgr);
            if (pipe == null) {
                return false;
            }
            boolean on = pipe.getClass().getSimpleName().contains("Deferred");
            if (!loggedState || on != lastState) {
                loggedState = true;
                lastState = on;
                com.gtnewhorizons.voxyangelica.common.Logger.info("VOXYIRIS shaderPack=" + on + " pipeline=" + pipe.getClass().getSimpleName());
            }
            return on;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean irisShadersEnabledInConfig0() {
        return false;
    }

    public static boolean irisShadersEnabledInConfig() {
        return false;
    }

    public static void disableIrisShaders() {
    }

    private static void disableIrisShaders0() {
    }
}
