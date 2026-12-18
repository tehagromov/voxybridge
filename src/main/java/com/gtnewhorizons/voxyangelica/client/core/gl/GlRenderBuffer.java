package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import org.lwjgl.opengl.GL30;

public class GlRenderBuffer extends TrackedObject {
    public final int id;

    public GlRenderBuffer(int format, int width, int height) {
        this.id = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, this.id);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, format, width, height);
    }

    @Override
    public void free() {
        super.free0();
        GL30.glDeleteRenderbuffers(this.id);
    }
}