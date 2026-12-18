package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;

import org.lwjgl.opengl.GLContext;
import org.lwjgl.opengl.KHRDebug;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public class GlDebug {
    public static final boolean GL_DEBUG = System.getProperty("voxy.glDebug", "false").equals("true");
    private static final boolean HAS_KHR_DEBUG = GLContext.getCapabilities().GL_KHR_debug;

    public static void push() {
        //glPushDebugGroup()
    }

    public static GlBuffer name(String name, GlBuffer buffer) {
        if (GL_DEBUG && HAS_KHR_DEBUG) {
            label(name, buffer.id);
        }
        return buffer;
    }

    public static <T extends Shader> T name(String name, T shader) {
        if (GL_DEBUG && HAS_KHR_DEBUG) {
            label(name, shader.id());
        }
        return shader;
    }

    public static GlFramebuffer name(String name, GlFramebuffer framebuffer) {
        if (GL_DEBUG && HAS_KHR_DEBUG) {
            label(name, framebuffer.id);
        }
        return framebuffer;
    }

    public static GlTexture name(String name, GlTexture texture) {
        if (GL_DEBUG && HAS_KHR_DEBUG) {
            label(name, texture.id);
        }
        return texture;
    }

    public static GlPersistentMappedBuffer name(String name, GlPersistentMappedBuffer buffer) {
        if (GL_DEBUG && HAS_KHR_DEBUG) {
            label(name, buffer.id);
        }
        return buffer;
    }

    private static void label(String name, int id) {
        ByteBuffer buf = ByteBuffer.wrap(name.getBytes(StandardCharsets.UTF_8));
        KHRDebug.glObjectLabel(0x8CE8 /* GL_OBJECT_LABEL */, id, buf);
    }
}