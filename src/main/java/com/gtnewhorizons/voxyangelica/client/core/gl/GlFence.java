package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import org.lwjgl.opengl.GL32;

public class GlFence extends TrackedObject {
    private final org.lwjgl.opengl.GLSync fence;
    private boolean signaled;

    public GlFence() {
        this.fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    public boolean signaled() {
        if (!this.signaled) {
            int val = GL32.glGetSync(this.fence, GL32.GL_SYNC_STATUS);
            if (val == GL32.GL_SIGNALED) {
                this.signaled = true;
            } else if (val != GL32.GL_UNSIGNALED) {
                throw new IllegalStateException("Unknown data from glGetSync: " + val);
            }
        }
        return this.signaled;
    }

    @Override
    public void free() {
        super.free0();
        GL32.glDeleteSync(this.fence);
    }
}