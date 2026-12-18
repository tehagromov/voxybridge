package com.gtnewhorizons.voxyangelica.client.core.model;

import java.util.Arrays;

//Port of me.cortex.voxy.client.core.model.ColourDepthTextureData, rewritten as a class (no record).
public final class ColourDepthTextureData {
    private final int[] colour;
    private final int[] depth;
    private final int width;
    private final int height;
    private final int hash;

    public ColourDepthTextureData(int[] colour, int[] depth, int width, int height) {
        this(colour, depth, width, height, width * 312337173 * (Arrays.hashCode(colour) ^ Arrays.hashCode(depth)) ^ height);
    }

    public ColourDepthTextureData(int[] colour, int[] depth, int width, int height, int hash) {
        this.colour = colour;
        this.depth = depth;
        this.width = width;
        this.height = height;
        this.hash = hash;
    }

    public int[] colour() {
        return colour;
    }

    public int[] depth() {
        return depth;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int hash() {
        return hash;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj == null) {
            return false;
        }
        ColourDepthTextureData other = (ColourDepthTextureData) obj;
        return this.hash == other.hash && Arrays.equals(other.colour, this.colour) && Arrays.equals(other.depth, this.depth);
    }

    @Override
    public int hashCode() {
        return this.hash;
    }

    @Override
    public ColourDepthTextureData clone() {
        return new ColourDepthTextureData(
                Arrays.copyOf(this.colour, this.colour.length),
                Arrays.copyOf(this.depth, this.depth.length),
                this.width, this.height, this.hash);
    }
}