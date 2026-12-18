package com.gtnewhorizons.voxyangelica.client.core.rendering.util;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;
import com.gtnewhorizons.voxyangelica.common.Logger;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL33;

import java.nio.IntBuffer;

//World-space biome tint map for smooth biome borders in the LoD.
//
//The per-biome LUT (BiomeColours) can only pick one colour per quad, so the
//border between two biomes was a hard line along the quad grid. This class
//builds a small coarse colour map of the world around the camera: three
//stacked tables (grass / foliage / water), 128x128 texels each, one texel per
//64 blocks (8 km span). The fragment shader samples it with bilinear filtering
//at the real world position, so grass and leaves blend smoothly from one biome
//into the next. The map is rebuilt only when the player moves more than
//~1000 blocks, so the per-frame cost is one distance check.
public final class BiomeColourMap {
    public static final int SIZE = 128;
    public static final int TEXEL_BLOCKS = 64;
    public static final int SPAN = SIZE * TEXEL_BLOCKS; // 8192 blocks
    private static final int TABLES = 3;

    private static GlTexture texture;
    private static int sampler = -1;
    private static int originX;
    private static int originZ;
    private static boolean built;
    private static World builtWorld;

    private static final int[][] biomeColours = new int[256][]; // [id] -> {grass, foliage, water} RGB

    private BiomeColourMap() {}

    private static void ensureTexture() {
        if (texture == null) {
            texture = new GlTexture().store(GL11.GL_RGBA8, 1, SIZE, SIZE * TABLES);
            texture.zero();
            sampler = GL33.glGenSamplers();
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL33.glSamplerParameteri(sampler, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
    }

    //Render thread only. Rebuilds the map when the camera left the current
    //1024-block cell (so the map stays centered around the player without any
    //per-frame work).
    public static void update(double camX, double camZ) {
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc == null ? null : mc.theWorld;
        if (world == null) {
            return;
        }
        ensureTexture();
        final int cell = 1024;
        final int ox = (int) (Math.floor((camX - SPAN / 2.0) / cell) * cell);
        final int oz = (int) (Math.floor((camZ - SPAN / 2.0) / cell) * cell);
        if (built && world == builtWorld && ox == originX && oz == originZ) {
            return;
        }
        originX = ox;
        originZ = oz;
        builtWorld = world;
        built = true;
        try {
            buildPixels(world, ox, oz);
        } catch (Throwable t) {
            built = false;
            Logger.warn("BiomeColourMap: build failed: " + t);
        }
    }

    private static void buildPixels(World world, int ox, int oz) {
        final int rowLen = SIZE;
        IntBuffer buf = BufferUtils.createIntBuffer(SIZE * SIZE * TABLES);
        final int[] colours = new int[3];
        for (int t = 0; t < TABLES; t++) {
            for (int tz = 0; tz < SIZE; tz++) {
                final int wz = oz + tz * TEXEL_BLOCKS + TEXEL_BLOCKS / 2;
                for (int tx = 0; tx < SIZE; tx++) {
                    final int wx = ox + tx * TEXEL_BLOCKS + TEXEL_BLOCKS / 2;
                    coloursFor(world, wx, wz, colours);
                    int rgb = colours[t];
                    buf.put((0xFF << 24) | ((rgb & 0xFF) << 16) | (((rgb >> 8) & 0xFF) << 8) | ((rgb >> 16) & 0xFF));
                }
            }
        }
        buf.flip();
        texture.uploadSub(0, 0, rowLen, SIZE * TABLES, buf);
    }

    private static void coloursFor(World world, int wx, int wz, int[] out) {
        BiomeGenBase biome;
        try {
            biome = world.getWorldChunkManager().getBiomeGenAt(wx, wz);
        } catch (Throwable t) {
            biome = null;
        }
        if (biome == null) {
            out[0] = 0x91BD59;
            out[1] = 0x48B518;
            out[2] = 0xFFFFFF;
            return;
        }
        int id = biome.biomeID & 0xFF;
        int[] cached = biomeColours[id];
        if (cached == null) {
            int grass;
            int foliage;
            int water;
            try {
                grass = biome.getBiomeGrassColor(0, 64, 0) & 0xFFFFFF;
            } catch (Throwable t) {
                grass = 0x91BD59;
            }
            try {
                foliage = biome.getBiomeFoliageColor(0, 64, 0) & 0xFFFFFF;
            } catch (Throwable t) {
                foliage = 0x48B518;
            }
            try {
                water = biome.getWaterColorMultiplier() & 0xFFFFFF;
            } catch (Throwable t) {
                water = 0xFFFFFF;
            }
            cached = new int[] { grass, foliage, water };
            biomeColours[id] = cached;
        }
        out[0] = cached[0];
        out[1] = cached[1];
        out[2] = cached[2];
    }

    public static boolean isReady() {
        return built && texture != null;
    }

    public static int getTextureId() {
        return texture == null ? 0 : texture.id;
    }

    public static int getOriginX() {
        return originX;
    }

    public static int getOriginZ() {
        return originZ;
    }

    public static void bind(int unit) {
        if (texture == null) {
            return;
        }
        GL33.glBindSampler(unit, sampler);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture.id);
    }

    public static void unbind(int unit) {
        GL33.glBindSampler(unit, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }
}
