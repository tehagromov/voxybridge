package com.voxybridge.bridge;

import com.voxybridge.common.Logger;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Single point of contact between this mod and the Angelica renderer.
 *
 * <p>Angelica replaces the fixed-function GL state handling of 1.7.10 with a
 * tracked {@code GLStateManager}, and its terrain renderer (Celeritas) reads fog
 * and texture unit state from that tracker instead of from the driver. Raw
 * {@code GL11} calls made by this mod therefore change the driver state, but not
 * what Angelica believes, and the two drift apart (dead HUD, wrong fog on the
 * chunks).
 *
 * <p>Every call here is reflective and every failure is non-fatal: with Angelica
 * absent the mod falls back to plain GL calls. Nothing in this class links
 * against Angelica classes at compile time.
 */
public final class AngelicaBridge {

    private static final String GLSM_CLASS = "com.gtnewhorizons.angelica.glsm.GLStateManager";

    //Angelica 2.x splits the fixed-function GL state into one class per feature
    //and moved the fog calls from GLStateManager to GLSMFog. Both are tried so
    //the mod works on 2.1.x and on 2.2.x.
    private static final String[] FOG_CLASSES = {
        "com.gtnewhorizons.angelica.glsm.GLSMFog",
        GLSM_CLASS,
    };

    private static final boolean PRESENT;
    private static boolean fogFailureLogged;
    private static boolean trackerFailureLogged;

    /**
     * Pushing this mod's restored bindings into Angelica's tracker is opt-in.
     *
     * <p>With it on, a test run on a Mesa/AMD stack lost the vanilla Celeritas
     * chunks while the LoD still drew, which points at the tracked state being
     * overwritten with values the chunk renderer does not expect. Keep it off
     * until the exact set of state the tracker needs is known; the raw GL
     * restore in {@code GlStateSaver} already leaves the driver correct.
     */
    private static final boolean SYNC_PROPERTY =
            Boolean.getBoolean("voxybridge.syncAngelicaTracker");

    /**
     * Tracker sync is always on when the LoD draws under a shader pack: there
     * the LoD pass runs on top of Iris' own state, and Celeritas then skips the
     * rebinds it thinks are already done - which is how the vanilla chunks
     * dropped to "C: 0" in one test run.
     */
    private static boolean syncEnabled() {
        return SYNC_PROPERTY
                || (com.voxybridge.client.core.util.IrisUtil.LOD_WITH_SHADERS
                    && com.voxybridge.client.core.util.IrisUtil.irisShaderPackEnabled());
    }

    static {
        boolean present;
        try {
            Class.forName(GLSM_CLASS, false, AngelicaBridge.class.getClassLoader());
            present = true;
        } catch (Throwable t) {
            present = false;
        }
        PRESENT = present;
    }

    private AngelicaBridge() {}

    /** True when Angelica's {@code GLStateManager} is on the classpath. */
    public static boolean isPresent() {
        return PRESENT;
    }

    /**
     * Sets the fixed-function fog range. Routes the write through Angelica's
     * tracker when it is present, because Celeritas applies the chunk fog in its
     * own shaders and uses the tracked fog end as its cull cutoff.
     *
     * @return true when the write went through Angelica's tracker
     */
    public static boolean setFogRange(float start, float end) {
        if (PRESENT) {
            for (String className : FOG_CLASSES) {
                try {
                    Class<?> fogClass = Class.forName(className);
                    Method fogf = fogClass.getMethod("glFogf", int.class, float.class);
                    fogf.invoke(null, GL11.GL_FOG_START, start);
                    fogf.invoke(null, GL11.GL_FOG_END, end);
                    return true;
                } catch (NoSuchMethodException | NoClassDefFoundError | ClassNotFoundException e) {
                    //Try the next Angelica generation.
                } catch (Throwable t) {
                    logFogFailure(t);
                    break;
                }
            }
        }
        GL11.glFogf(GL11.GL_FOG_START, start);
        GL11.glFogf(GL11.GL_FOG_END, end);
        return false;
    }

    /**
     * Writes raw GL bindings back into Angelica's tracker beliefs, so that the
     * parts of the frame drawn after this mod see the state that is really bound.
     *
     * @param program        current shader program id (0 for fixed function)
     * @param vao            current vertex array object id
     * @param activeTexture  raw {@code GL_TEXTURE0 + n} value
     * @param boundTextures  per-unit texture bindings, unit 0 first
     * @param drawFramebuffer current draw framebuffer id
     * @param readFramebuffer current read framebuffer id
     * @return true when the tracker was updated
     */
    public static boolean syncGlTracker(int program, int vao, int activeTexture,
                                        int[] boundTextures, int drawFramebuffer, int readFramebuffer) {
        if (!PRESENT || !syncEnabled()) {
            return false;
        }
        try {
            // Go through Angelica's own bind functions instead of writing the
            // tracker fields: the values pushed here are the ones this mod just
            // restored, so the tracker ends up agreeing with the driver by
            // construction and survives internal refactors of the state class.
            if (!invoke("com.gtnewhorizons.angelica.glsm.GLSMPrograms", "glUseProgram",
                    new Class<?>[] { int.class }, program)) {
                return false;
            }
            invoke("com.gtnewhorizons.angelica.glsm.GLSMVertexInput", "glBindVertexArray",
                    new Class<?>[] { int.class }, vao);
            invoke("com.gtnewhorizons.angelica.glsm.GLSMTextures", "glActiveTexture",
                    new Class<?>[] { int.class }, activeTexture);
            for (int unit = 0; unit < boundTextures.length; unit++) {
                invoke("com.gtnewhorizons.angelica.glsm.GLSMTextures", "glActiveTexture",
                        new Class<?>[] { int.class }, GL13.GL_TEXTURE0 + unit);
                invoke("com.gtnewhorizons.angelica.glsm.GLSMTextures", "glBindTexture",
                        new Class<?>[] { int.class, int.class }, GL11.GL_TEXTURE_2D, boundTextures[unit]);
            }
            invoke("com.gtnewhorizons.angelica.glsm.GLSMTextures", "glActiveTexture",
                    new Class<?>[] { int.class }, activeTexture);
            invoke("com.gtnewhorizons.angelica.glsm.GLSMFramebuffer", "glBindFramebuffer",
                    new Class<?>[] { int.class, int.class }, GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
            invoke("com.gtnewhorizons.angelica.glsm.GLSMFramebuffer", "glBindFramebuffer",
                    new Class<?>[] { int.class, int.class }, GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
            return true;
        } catch (Throwable t) {
            if (!trackerFailureLogged) {
                trackerFailureLogged = true;
                Logger.warn("Voxy Bridge: Angelica tracker sync failed, raw GL restore only: " + t);
            }
            return false;
        }
    }

    /** Calls one static method of an Angelica class; false when it is absent. */
    private static boolean invoke(String className, String methodName, Class<?>[] types, Object... args) {
        try {
            Method method = Class.forName(className).getMethod(methodName, types);
            method.invoke(null, args);
            return true;
        } catch (NoSuchMethodException | ClassNotFoundException | NoClassDefFoundError e) {
            return false;
        } catch (Throwable t) {
            throw new IllegalStateException(className + "." + methodName + " failed", t);
        }
    }

    private static void logFogFailure(Throwable t) {
        if (fogFailureLogged) {
            return;
        }
        fogFailureLogged = true;
        Logger.warn("Voxy Bridge: Angelica fog hook failed, falling back to raw GL: " + t);
    }
}
