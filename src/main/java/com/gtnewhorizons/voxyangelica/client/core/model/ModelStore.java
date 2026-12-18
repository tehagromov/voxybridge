package com.gtnewhorizons.voxyangelica.client.core.model;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;

//Model data backing store: per-model BlockModel structs (SSBO) + the shared
//block-model texture atlas (tile layout must match quads.frag addressing:
//model tile 48x32 at ((id&0xFF)*48, ((id>>8)&0xFF)*32), six 16x16 faces in a
//3x2 grid in DOWN,UP,NORTH,SOUTH,WEST,EAST order).
public class ModelStore {
    //Matches the upstream atlas geometry (MODEL_TEXTURE_SIZE 16, 256x256 tiles)
    public static final int ATLAS_TILE_W = ModelConstants.MODEL_TEXTURE_SIZE * 3;
    public static final int ATLAS_TILE_H = ModelConstants.MODEL_TEXTURE_SIZE * 2;
    public static final int ATLAS_W = ATLAS_TILE_W * 256;
    public static final int ATLAS_H = ATLAS_TILE_H * 256;
    //Matches upstream (store levels = trailingZeros(16)); sampler clamps LOD.
    public static final int ATLAS_LEVELS = ModelConstants.LAYERS;
    public static final int MAX_MODELS = ModelConstants.MAX_MODELS;

    private final int modelBuffer;
    //Biome tint LUT (see BiomeColours): colourData[] in quad_util.glsl. Kept
    //separate from modelBuffer - binding the model structs there (the old
    //behaviour) made every biome-coloured lookup read a BlockModel as a colour.
    private final int colourBuffer;
    private final GlTexture atlas;
    private final int blockSampler;

    public ModelStore() {
        this.modelBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, this.modelBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ModelConstants.MODEL_SIZE * MAX_MODELS, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);

        //White = "no tint" so the buffer is safe to sample before the first
        //real palette upload (a zero-filled table would paint everything black).
        this.colourBuffer = GL15.glGenBuffers();
        this.uploadBiomeColours(null);

        this.atlas = new GlTexture().store(GL11.GL_RGBA8, ATLAS_LEVELS, ATLAS_W, ATLAS_H);
        this.atlas.zero();

        this.blockSampler = GL33.glGenSamplers();
        GL33.glSamplerParameteri(this.blockSampler, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST_MIPMAP_LINEAR);
        GL33.glSamplerParameteri(this.blockSampler, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        //Each model owns a 48x32 tile (six 16px faces) and sits right next to other
        //models in one huge atlas, so coarse mip levels average ACROSS faces and
        //across models: distant leaves/grass/dirt/stone all turned grey mush.
        //Level 3 keeps a mip texel at 8px, i.e. inside a single 16px face, so
        //distant terrain keeps its colour without atlas bleed.
        GL33.glSamplerParameteri(this.blockSampler, GL12.GL_TEXTURE_MAX_LOD, 3);
        GL33.glSamplerParameteri(this.blockSampler, GL12.GL_TEXTURE_MIN_LOD, 0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.atlas.id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST_MIPMAP_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    public static int tileX(int clientId) {
        return (clientId & 0xFF) * ATLAS_TILE_W;
    }

    public static int tileY(int clientId) {
        return ((clientId >> 8) & 0xFF) * ATLAS_TILE_H;
    }

    public GlTexture getAtlas() {
        return this.atlas;
    }

    public int getModelBuffer() {
        return this.modelBuffer;
    }

    //modelBindingIndex: BlockModel structs. colourBindingIndex: biome tint LUT
    //sampled by quad_util.glsl for models flagged hasBiomeLUT.
    //textureBindingIndex: sampler unit for blockModelAtlas.
    public void bind(int modelBindingIndex, int colourBindingIndex, int textureBindingIndex) {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, modelBindingIndex, this.modelBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, colourBindingIndex, this.colourBuffer);
        org.lwjgl.opengl.GL13.glActiveTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0 + textureBindingIndex);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.atlas.id);
        GL33.glBindSampler(textureBindingIndex, this.blockSampler);
    }

    //Rebuilds the biome palette. Cheap (a few hundred biome colour lookups)
    //and must run on the GL thread; call it when the colourisers are known to
    //be cooked (first model upload) and after a resource reload. mapper
    //supplies the biome ordering the packed quads were encoded with; null
    //leaves the table white (no tint).
    public void uploadBiomeColours(com.gtnewhorizons.voxyangelica.common.voxelization.Mapper mapper) {
        java.nio.IntBuffer buf = org.lwjgl.BufferUtils.createIntBuffer(BiomeColours.COUNT);
        buf.put(BiomeColours.build(mapper));
        buf.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, this.colourBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, buf, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    public void free() {
        GL15.glDeleteBuffers(this.colourBuffer);
        GL15.glDeleteBuffers(this.modelBuffer);
        this.atlas.free();
        GL33.glDeleteSamplers(this.blockSampler);
    }
}
