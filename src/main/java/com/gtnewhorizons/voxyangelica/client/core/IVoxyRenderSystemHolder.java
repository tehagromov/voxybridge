package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.core.util.VoxyRenderSystem;

public interface IVoxyRenderSystemHolder {
    VoxyRenderSystem voxy$getRenderSystem();
    void voxy$shutdownRenderer();
    void voxy$createRenderer();
    void voxy$setWorld(Object world);

    //MC-agnostic stand-in: the integration layer overrides/updates this once a
    //render system has been constructed.
    static VoxyRenderSystem getNullable() {
        return null;
    }
}