package com.gtnewhorizons.voxyangelica.client;

import com.gtnewhorizons.voxyangelica.client.core.gl.Capabilities;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.SharedIndexBuffer;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.commonImpl.VoxyCommon;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileLock;
import java.nio.channels.NonWritableChannelException;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.function.Consumer;
import java.util.function.Function;

public class VoxyClient {
    private static final HashSet<String> FREX = new HashSet<>();
    private static FileLock EXCLUSIVE_LOCK;
    public static void initVoxyClient() {
        //NB: this method is not called anywhere on the 1.7.10 port (verified by
        //grep) - the build marker lives in VoxyRenderSystem's constructor.
        Capabilities.init();

        boolean systemSupported = Capabilities.INSTANCE.compute && Capabilities.INSTANCE.indirectParameters && !Capabilities.INSTANCE.hasBrokenDepthSampler;
        if (!systemSupported) {
             Logger.error("Voxy is unsupported on your system.");
        }

        if (systemSupported && System.getProperty("voxy.exclusiveLock", "false").equalsIgnoreCase("true")) {
            var vf = Paths.get(".voxy");
            if (!vf.toFile().isDirectory()) {
                vf.toFile().mkdir();
            }
            try {
                FileOutputStream fis = new FileOutputStream(vf.resolve("voxy.lock").toFile());
                EXCLUSIVE_LOCK = fis.getChannel().lock(0, Long.MAX_VALUE, false);
            } catch (NonWritableChannelException | IOException e) {
                Logger.error("Failed to acquire exclusive voxy lock file, mod will be disabled");
                systemSupported = false;
            }
        }

        if (systemSupported) {
            SharedIndexBuffer.INSTANCE.id();

            if (!Capabilities.INSTANCE.subgroup) {
                Logger.warn("GPU does not support subgroup operations, expect some performance degradation");
            }
        }
    }

    public static boolean isFrexActive() {
        return !FREX.isEmpty();
    }

    public static int getOcclusionDebugState() {
        return occlusionDebugState;
    }

    private static int occlusionDebugState;

    //0 = normal, 1 = frozen traversal, 2 = frozen draws, 3 = wireframe.
    //Driven by /voxymodels wire <n> (TEMP diagnostics).
    public static void setOcclusionDebugState(int state) {
        occlusionDebugState = state;
        Logger.info("Voxy occlusion debug state -> " + state);
    }

    public static boolean isStencilKill() {
        return stencilKill;
    }

    private static boolean stencilKill;

    //TEMP DIAG: bypass the stencil mask in the LoD render pass to see whether
    //the mask is what zeroes the coverage.
    public static void setStencilKill(boolean kill) {
        stencilKill = kill;
        Logger.info("Voxy stencil kill -> " + kill);
    }

    public static boolean disableSodiumChunkRender() {
        return false;
    }
}