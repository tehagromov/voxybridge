package com.gtnewhorizons.voxyangelica.client.core.util;

import com.gtnewhorizons.voxyangelica.client.core.rendering.bounding.IBoundStore;

public class VoxyRenderSystem {
    private VoxyRenderSystem() {}

    //MC-agnostic stand-in for the vanilla render distance, in blocks.
    public static float getVanillaRenderDistance() {
        return IBoundStore.getRenderDistanceBlocks();
    }

    //The depth texture of the vanilla world render, captured by the render-loop
    //mixin into a framebuffer that carries a real depth texture. Only valid
    //between the mixin's swap-in and restore of the render target.
    private static int activeDepthTextureId = 0;
    private static int activeDepthWidth = 0;
    private static int activeDepthHeight = 0;
    private static boolean captureActive = true;

    public static void setWorldDepthCapture(boolean active) {
        captureActive = active;
    }

    public static boolean isWorldDepthCaptureRequested() {
        return captureActive;
    }

    public static void setActiveWorldDepthTexture(int id, int width, int height) {
        activeDepthTextureId = id;
        activeDepthWidth = width;
        activeDepthHeight = height;
    }

    public static void clearActiveWorldDepthTexture() {
        activeDepthTextureId = 0;
    }

    public static int getActiveWorldDepthTextureId() {
        return activeDepthTextureId;
    }

    public static int getActiveWorldDepthWidth() {
        return activeDepthWidth;
    }

    public static int getActiveWorldDepthHeight() {
        return activeDepthHeight;
    }

    //Scene depth INCLUDING the vanilla cloud layer, for the composite's per-pixel
    //"is the LoD actually in front of what the world already drew" test. Separate
    //from the mask texture above, which must stay terrain-only.
    private static int sceneDepthTextureId = 0;

    public static void setSceneWorldDepthTexture(int id, int width, int height) {
        sceneDepthTextureId = id;
    }

    public static void clearSceneWorldDepthTexture() {
        sceneDepthTextureId = 0;
    }

    public static int getSceneWorldDepthTextureId() {
        return sceneDepthTextureId;
    }
}