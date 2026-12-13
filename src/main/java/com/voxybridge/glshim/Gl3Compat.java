package com.voxybridge.glshim;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;

import java.nio.ByteBuffer;

/**
 * LWJGL3 style GL API on top of LWJGL2.
 *
 * <p>Modern code (Voxy upstream, and the GL part of this port) is written
 * against the LWJGL3 bindings: direct state access textures and buffers,
 * separate attribute formats and {@code glBindTextureUnit}. Minecraft 1.7.10
 * runs LWJGL2, which has none of those entry points.
 *
 * <p>This class gives the LWJGL3 names, implemented with the LWJGL2 calls that
 * exist on the 1.7.10 stack. Each method saves the binding it changes and puts
 * it back, so callers can keep using the stateless style.
 *
 * <p>Only desktop GL and the LWJGL2 shipped with 1.7.10 are used. If an entry
 * point is missing on the driver, the method falls back to the closest
 * equivalent that is available.
 */
public final class Gl3Compat {

    private Gl3Compat() {}

    // ---------------------------------------------------------------- texture

    /** LWJGL3 {@code glCreateTexture()}: makes one texture name. */
    public static int createTexture() {
        return GL11.glGenTextures();
    }

    public static void deleteTexture(int id) {
        GL11.glDeleteTextures(id);
    }

    /** LWJGL3 {@code glTextureParameteri()}: sets a parameter on a named texture. */
    public static void textureParameteri(int id, int pname, int value) {
        int previous = bindTexture2D(id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, pname, value);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }

    /**
     * LWJGL3 {@code glTextureStorage2D()}. Uses {@code glTexStorage2D} when the
     * driver has GL 4.2, otherwise allocates level 0 with {@code glTexImage2D}
     * and leaves the other levels to the caller.
     */
    public static void textureStorage2D(int id, int levels, int internalFormat, int width, int height) {
        int previous = bindTexture2D(id);
        if (Capabilities.hasTexStorage) {
            GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, levels, internalFormat, width, height);
        } else {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, width, height, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }

    /** LWJGL3 {@code glTextureSubImage2D()}. */
    public static void textureSubImage2D(int id, int level, int x, int y, int width, int height,
                                         int format, int type, ByteBuffer pixels) {
        int previous = bindTexture2D(id);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, level, x, y, width, height, format, type, pixels);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
    }

    /**
     * LWJGL3 {@code glBindTextureUnit()}. LWJGL2 has no such call, so the unit
     * is selected, the texture is bound there and both are put back.
     */
    public static void bindTextureUnit(int unit, int id) {
        int previousActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int target = GL13.GL_TEXTURE0 + unit;
        GL13.glActiveTexture(target);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
        GL13.glActiveTexture(previousActive);
    }

    private static int bindTexture2D(int id) {
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        return previous;
    }

    // ----------------------------------------------------------------- buffer

    public static int createBuffer() {
        return GL15.glGenBuffers();
    }

    public static void deleteBuffer(int id) {
        GL15.glDeleteBuffers(id);
    }

    /** LWJGL3 {@code glNamedBufferData()}. */
    public static void namedBufferData(int id, ByteBuffer data, int usage) {
        int previous = bindBuffer(GL15.GL_ARRAY_BUFFER, id);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, data, usage);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previous);
    }

    public static void namedBufferData(int id, long size, int usage) {
        int previous = bindBuffer(GL15.GL_ARRAY_BUFFER, id);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, size, usage);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previous);
    }

    /** LWJGL3 {@code glNamedBufferSubData()}. */
    public static void namedBufferSubData(int id, long offset, ByteBuffer data) {
        int previous = bindBuffer(GL15.GL_ARRAY_BUFFER, id);
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, offset, data);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previous);
    }

    /** LWJGL3 {@code glBindBufferBase()} keeps its signature in LWJGL2. */
    public static void bindBufferBase(int target, int index, int id) {
        GL30.glBindBufferBase(target, index, id);
    }

    private static int bindBuffer(int target, int id) {
        int previous = GL11.glGetInteger(target == GL15.GL_ARRAY_BUFFER
                ? GL15.GL_ARRAY_BUFFER_BINDING
                : GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        GL15.glBindBuffer(target, id);
        return previous;
    }

    // ------------------------------------------------------------- framebuffer

    public static int createFramebuffer() {
        return GL30.glGenFramebuffers();
    }

    public static void deleteFramebuffer(int id) {
        GL30.glDeleteFramebuffers(id);
    }

    /** LWJGL3 {@code glNamedFramebufferTexture()}. */
    public static void namedFramebufferTexture(int framebuffer, int attachment, int texture, int level) {
        int previous = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, texture, level);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previous);
    }

    /** LWJGL3 {@code glBlitNamedFramebuffer()}. */
    public static void blitNamedFramebuffer(int readFramebuffer, int drawFramebuffer,
                                            int srcX0, int srcY0, int srcX1, int srcY1,
                                            int dstX0, int dstY0, int dstX1, int dstY1,
                                            int mask, int filter) {
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        GL30.glBlitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
    }

    // -------------------------------------------------------------------- vao

    public static int createVertexArray() {
        return GL30.glGenVertexArrays();
    }

    public static void deleteVertexArray(int id) {
        GL30.glDeleteVertexArrays(id);
    }

    /**
     * LWJGL3 {@code glVertexArrayVertexBuffer()} plus the attribute format
     * calls that go with it: binds the VAO, then the buffer, and points one
     * attribute at it.
     */
    public static void vertexArrayAttribute(int vao, int buffer, int attribIndex, int components,
                                            int type, boolean normalized, int stride, long offset,
                                            int divisor) {
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int previousBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        GL20.glEnableVertexAttribArray(attribIndex);
        GL20.glVertexAttribPointer(attribIndex, components, type, normalized, stride, offset);
        if (divisor != 0 && Capabilities.hasInstancing) {
            GL33.glVertexAttribDivisor(attribIndex, divisor);
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, previousBuffer);
        GL30.glBindVertexArray(previousVao);
    }

    /** LWJGL3 {@code glVertexArrayElementBuffer()}. */
    public static void vertexArrayElementBuffer(int vao, int buffer) {
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, buffer);
        GL30.glBindVertexArray(previousVao);
    }

    /** Driver features this shim cares about. */
    public static final class Capabilities {
        public static final boolean hasTexStorage;
        public static final boolean hasInstancing;

        static {
            org.lwjgl.opengl.ContextCapabilities caps = org.lwjgl.opengl.GLContext.getCapabilities();
            hasTexStorage = caps.OpenGL42 || caps.GL_ARB_texture_storage;
            hasInstancing = caps.OpenGL33 || caps.GL_ARB_instanced_arrays;
        }

        private Capabilities() {}
    }
}
