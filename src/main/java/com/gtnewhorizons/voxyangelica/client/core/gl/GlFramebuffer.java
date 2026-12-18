package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import java.nio.IntBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

public class GlFramebuffer extends TrackedObject {
    public final int id;
    public GlFramebuffer() {
        this.id = GL30.glGenFramebuffers();
    }

    public GlFramebuffer bind(int attachment, GlTexture texture) {
        return this.bind(attachment, texture, 0);
    }

    public GlFramebuffer bind(int attachment, int texture) {
        return this.bind(attachment, texture, 0);
    }

    public GlFramebuffer bind(int attachment, int texture, int lvl) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.id);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, attachment, org.lwjgl.opengl.GL11.GL_TEXTURE_2D, texture, lvl);
        return this;
    }

    public GlFramebuffer bind(int attachment, GlTexture texture, int lvl) {
        return this.bind(attachment, texture.id, lvl);
    }

    public GlFramebuffer bind(int attachment, GlRenderBuffer buffer) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.id);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, attachment, GL30.GL_RENDERBUFFER, buffer.id);
        return this;
    }

    public GlFramebuffer setDrawBuffers(int... buffers) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.id);
        IntBuffer buf = BufferUtils.createIntBuffer(buffers.length);
        buf.put(buffers);
        buf.flip();
        GL20.glDrawBuffers(buf);
        return this;
    }

    @Override
    public void free() {
        super.free0();
        GL30.glDeleteFramebuffers(this.id);
    }

    public GlFramebuffer verify() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.id);
        int code;
        if ((code = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)) != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Framebuffer incomplete with error code: " + code);
        }
        return this;
    }

    public GlFramebuffer name(String name) {
        return GlDebug.name(name, this);
    }
}