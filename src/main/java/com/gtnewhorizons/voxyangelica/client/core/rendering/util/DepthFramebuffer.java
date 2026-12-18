package com.gtnewhorizons.voxyangelica.client.core.rendering.util;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlFramebuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL30;

import static org.lwjgl.opengl.GL11.GL_DEPTH;
import static org.lwjgl.opengl.GL11.GL_STENCIL;
import static org.lwjgl.opengl.GL14.GL_DEPTH_COMPONENT24;
import static org.lwjgl.opengl.GL30.GL_DEPTH_ATTACHMENT;
import static org.lwjgl.opengl.GL30.GL_DEPTH_STENCIL_ATTACHMENT;
import static org.lwjgl.opengl.GL30.glBindFramebuffer;
import static org.lwjgl.opengl.GL30.glClearBuffer;

public class DepthFramebuffer {
    private final int depthType;
    private GlTexture depthBuffer;
    public final GlFramebuffer framebuffer = new GlFramebuffer();

    public DepthFramebuffer() {
        this(GL_DEPTH_COMPONENT24);
    }

    public DepthFramebuffer(int depthType) {
        this.depthType = depthType;
    }

    public boolean resize(int width, int height) {
        if (this.depthBuffer == null || this.depthBuffer.getWidth() != width || this.depthBuffer.getHeight() != height) {
            if (this.depthBuffer != null) {
                this.depthBuffer.free();
            }
            this.depthBuffer = new GlTexture().store(this.depthType, 1, width, height);
            this.framebuffer.bind(this.getDepthAttachmentType(), this.depthBuffer).verify();
            return true;
        }
        return false;
    }

    public int getDepthAttachmentType() {
        return this.depthType == GL30.GL_DEPTH24_STENCIL8 ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
    }

    public void clear(float depth) {
        glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.framebuffer.id);
        //NB: LWJGL2's glClearBuffer demands >= 4 REMAINING elements regardless
        //of type (only the first is consumed for depth).
        FloatBuffer buf = BufferUtils.createFloatBuffer(4);
        buf.put(depth).put(0).put(0).put(0);
        buf.flip();
        glClearBuffer(GL_DEPTH, 0, buf);
    }

    public void clearStencil(int to) {
        glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.framebuffer.id);
        IntBuffer buf = BufferUtils.createIntBuffer(4);
        buf.put(to).put(0).put(0).put(0);
        buf.flip();
        glClearBuffer(GL_STENCIL, 0, buf);
    }

    public GlTexture getDepthTex() {
        return this.depthBuffer;
    }

    public void free() {
        this.framebuffer.free();
        if (this.depthBuffer != null) {
            this.depthBuffer.free();
        }
    }

    public void bind() {
        glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.framebuffer.id);
    }

    public int getFormat() {
        return this.depthType;
    }
}