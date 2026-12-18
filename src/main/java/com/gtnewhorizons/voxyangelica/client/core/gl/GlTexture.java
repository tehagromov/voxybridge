package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import static org.lwjgl.opengl.GL30.GL_DEPTH24_STENCIL8;

public class GlTexture extends TrackedObject {
    public final int id;
    private final int type;
    private int format;
    private int width;
    private int height;
    private int levels;
    private boolean hasAllocated;

    private static int COUNT;
    private static long ESTIMATED_TOTAL_SIZE;

    public GlTexture() {
        this(GL11.GL_TEXTURE_2D);
    }

    public GlTexture(int type) {
        this.id = GL11.glGenTextures();
        this.type = type;
        COUNT++;
    }

    public GlTexture store(int format, int levels, int width, int height) {
        if (this.hasAllocated) {
            throw new IllegalStateException("Texture already allocated");
        }
        this.hasAllocated = true;

        this.format = format;
        if (this.type == GL11.GL_TEXTURE_2D) {
            this.width = width;
            this.height = height;
            this.levels = levels;
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.id);
            for (int lvl = 0; lvl < levels; lvl++) {
                int lw = Math.max(width >> lvl, 1);
                int lh = Math.max(height >> lvl, 1);
                //Depth internal formats need matching pixel transfer format/type,
                //otherwise the texture is incomplete (upstream maps DEPTH24 ->
                //DEPTH_COMPONENT/FLOAT; the DH-port collapse to RGBA/UBYTE broke it).
                int pixelFormat = format == GL_DEPTH24_STENCIL8 ? GL30.GL_DEPTH_STENCIL : (format == GL14.GL_DEPTH_COMPONENT24 ? GL11.GL_DEPTH_COMPONENT : (format == GL30.GL_R32UI ? GL30.GL_RED_INTEGER : (format == GL30.GL_R32F ? GL11.GL_RED : (format == GL30.GL_RG16F ? GL11.GL_RGBA : GL11.GL_RGBA))));
                int pixelType = format == GL_DEPTH24_STENCIL8 ? GL30.GL_UNSIGNED_INT_24_8 : (format == GL14.GL_DEPTH_COMPONENT24 || format == GL30.GL_R32F ? GL11.GL_FLOAT : (format == GL30.GL_R32UI ? GL11.GL_UNSIGNED_INT : GL11.GL_UNSIGNED_BYTE));
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, lvl, format, lw, lh, 0, pixelFormat, pixelType, (java.nio.ByteBuffer) null);
            }
            GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        } else {
            throw new IllegalStateException("Unknown texture type");
        }
        ESTIMATED_TOTAL_SIZE += this.getEstimatedSize();
        return this;
    }

    @Override
    public void free() {
        if (this.hasAllocated) {
            ESTIMATED_TOTAL_SIZE -= this.getEstimatedSize();
        }
        COUNT--;
        this.hasAllocated = false;
        super.free0();
        GL11.glDeleteTextures(this.id);
    }

    public GlTexture name(String name) {
        this.assertAllocated();
        return GlDebug.name(name, this);
    }

    public int getWidth() {
        this.assertAllocated();
        return this.width;
    }

    public int getHeight() {
        this.assertAllocated();
        return this.height;
    }

    public int getLevels() {
        this.assertAllocated();
        return this.levels;
    }

    public int getFormat() {
        this.assertAllocated();
        return this.format;
    }

    public int getPixelTransferFormat() {
        this.assertAllocated();
        if (this.format == GL11.GL_RGBA8) {
            return GL11.GL_RGBA;
        } else if (this.format == GL30.GL_RG16F) {
            return GL11.GL_RGBA;
        } else if (this.format == GL30.GL_R32UI) {
            return GL30.GL_RED_INTEGER;
        } else if (this.format == GL30.GL_R32F) {
            return GL11.GL_RED;
        } else if (this.format == GL14.GL_DEPTH_COMPONENT32) {
            return GL11.GL_DEPTH_COMPONENT;
        } else if (this.format == GL14.GL_DEPTH_COMPONENT24) {
            return GL11.GL_DEPTH_COMPONENT;
        } else if (this.format == GL30.GL_DEPTH24_STENCIL8) {
            return GL30.GL_DEPTH_STENCIL;
        } else {
            throw new IllegalStateException("Unknown format");
        }
    }

    private long getEstimatedSize() {
        this.assertAllocated();
        long elemSize;
        if (this.format == GL30.GL_R32UI || this.format == GL11.GL_RGBA8 ||
                this.format == GL30.GL_DEPTH24_STENCIL8 || this.format == GL30.GL_R32F || this.format == GL30.GL_RG16F) {
            elemSize = 4;
        } else if (this.format == GL14.GL_DEPTH_COMPONENT24 || this.format == GL30.GL_DEPTH_COMPONENT32F ||
                this.format == GL14.GL_DEPTH_COMPONENT32) {
            elemSize = 4;
        } else {
            throw new IllegalStateException("Unknown element size");
        }

        long size = 0;
        for (int lvl = 0; lvl < this.levels; lvl++) {
            size += Math.max(((long) this.width) >> lvl, 1) * Math.max(((long) this.height) >> lvl, 1) * elemSize;
        }
        return size;
    }

    public void assertAllocated() {
        if (!this.hasAllocated) {
            throw new IllegalStateException("Texture not yet allocated");
        }
    }

    public GlTexture zero() {
        this.assertAllocated();
        for (int lvl = 0; lvl < this.levels; lvl++) {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.id);
            int lw = Math.max(this.width >> lvl, 1);
            int lh = Math.max(this.height >> lvl, 1);
            int extFormat = this.getPixelTransferFormat();
            int type;
            if (this.format == GL11.GL_RGBA8) {
                type = GL11.GL_UNSIGNED_BYTE;
            } else if (this.format == GL30.GL_R32UI) {
                type = GL11.GL_UNSIGNED_INT;
            } else {
                type = GL11.GL_FLOAT;
            }
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, lvl, this.format, lw, lh, 0, extFormat, type, (java.nio.ByteBuffer) null);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        }
        return this;
    }

    public void uploadSub(int x, int y, int w, int h, java.nio.IntBuffer pixels) {
        this.assertAllocated();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.id);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    public void generateMipmaps() {
        this.assertAllocated();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.id);
        GL30.glGenerateMipmap(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    public static int getCount() {
        return COUNT;
    }

    public static long getEstimatedTotalSize() {
        return ESTIMATED_TOTAL_SIZE;
    }
}