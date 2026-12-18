package com.gtnewhorizons.voxyangelica.client.core.rendering.util;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlFramebuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlVertexArray;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL45;

import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NONE;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T;
import static org.lwjgl.opengl.GL11.GL_TRIANGLE_FAN;
import static org.lwjgl.opengl.GL11.glDisable;
import static org.lwjgl.opengl.GL11.glDrawArrays;
import static org.lwjgl.opengl.GL11.glGetInteger;
import static org.lwjgl.opengl.GL11.glViewport;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.glActiveTexture;
import static org.lwjgl.opengl.GL14.GL_TEXTURE_COMPARE_MODE;
import static org.lwjgl.opengl.GL30.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30.GL_DRAW_FRAMEBUFFER_BINDING;
import static org.lwjgl.opengl.GL30.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30.GL_R32F;
import static org.lwjgl.opengl.GL12.GL_TEXTURE_BASE_LEVEL;
import static org.lwjgl.opengl.GL12.GL_TEXTURE_MAX_LEVEL;
import static org.lwjgl.opengl.GL30.glBindFramebuffer;
import static org.lwjgl.opengl.GL30.glBindVertexArray;
import static org.lwjgl.opengl.GL11.glTexParameteri;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33.glSamplerParameteri;
import static org.lwjgl.opengl.GL42.GL_FRAMEBUFFER_BARRIER_BIT;
import static org.lwjgl.opengl.GL42.GL_TEXTURE_FETCH_BARRIER_BIT;
import static org.lwjgl.opengl.GL42.glMemoryBarrier;

public class HiZBuffer2 {
    private final Shader hizMip = Shader.make()
            .add(ShaderType.COMPUTE, "voxy:hiz/hiz.comp")
            .compile();
    private final Shader hizInitial = Shader.make()
            .add(ShaderType.VERTEX, "voxy:hiz/blit.vsh")
            .add(ShaderType.FRAGMENT, "voxy:hiz/blit.fsh")
            .define("OUTPUT_COLOUR")
            .compile();
    private final GlFramebuffer fb = new GlFramebuffer().name("HiZ");
    private final int sampler = glGenSamplers();
    private final int type;
    private GlTexture texture;
    private int levels;
    private int width;
    private int height;

    public HiZBuffer2() {
        this(GL30.GL_R32F);
    }
    public HiZBuffer2(int type) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, this.fb.id);
        GL11.glDrawBuffer(GL_COLOR_ATTACHMENT0);
        this.type = type;
    }

    private void alloc(int width, int height) {
        this.levels = Math.min(7, (int) Math.ceil(Math.log(Math.max(width, height)) / Math.log(2)));

        this.texture = new GlTexture().store(this.type, this.levels, width, height).name("HiZ");
        GL11.glBindTexture(GL_TEXTURE_2D, this.texture.id);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        glSamplerParameteri(this.sampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
        glSamplerParameteri(this.sampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glSamplerParameteri(this.sampler, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        glSamplerParameteri(this.sampler, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(this.sampler, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        this.width  = width;
        this.height = height;

        this.fb.bind(GL_COLOR_ATTACHMENT0, this.texture, 0).verify();
    }

    public void buildMipChain(int srcDepthTex, int width, int height) {
        if (this.width != Integer.highestOneBit(width) || this.height != Integer.highestOneBit(height)) {
            if (this.texture != null) {
                this.texture.free();
                this.texture = null;
            }
            this.alloc(Integer.highestOneBit(width), Integer.highestOneBit(height));
        }

        {//Mip down to initial chain
            int boundFB = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);

            glBindVertexArray(GlVertexArray.STATIC_VAO);
            this.hizInitial.bind();
            glBindFramebuffer(GL_FRAMEBUFFER, this.fb.id);

            glDisable(GL_DEPTH_TEST);

            glActiveTexture(GL_TEXTURE0);
            GL11.glBindTexture(GL_TEXTURE_2D, srcDepthTex);
            glBindSampler(0, this.sampler);
            GL20.glUniform1i(0, 0);

            glViewport(0, 0, this.width, this.height);

            glDrawArrays(GL_TRIANGLE_FAN, 0, 4);

            GL45.glTextureBarrier();
            glMemoryBarrier(GL_FRAMEBUFFER_BARRIER_BIT | GL_TEXTURE_FETCH_BARRIER_BIT);

            glBindFramebuffer(GL_FRAMEBUFFER, boundFB);
            glViewport(0, 0, width, height);
            glBindVertexArray(0);
        }

        {//Compute based Mipping
            this.hizMip.bind();

            GL20.glUniform2f(0, 1f / this.width, 1f / this.height);
            glActiveTexture(GL_TEXTURE0);
            GL11.glBindTexture(GL_TEXTURE_2D, this.texture.id);
            glBindSampler(0, this.sampler);
            for (int i = 1; i < 7; i++) {
                GL42.glBindImageTexture(i, this.texture.id, i, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32F);
            }

            GL43.glDispatchCompute(this.width / 64, this.height / 64, 1);

            glBindSampler(0, 0);
            for (int i = 0; i < 7; i++) {
                glActiveTexture(GL13.GL_TEXTURE0 + i);
                GL11.glBindTexture(GL_TEXTURE_2D, 0);
            }
        }
    }

    public void free() {
        this.fb.free();
        if (this.texture != null) {
            this.texture.free();
            this.texture = null;
        }
        GL33.glDeleteSamplers(this.sampler);
        this.hizInitial.free();
        this.hizMip.free();
    }

    public int getHizTextureId() {
        return this.texture.id;
    }

    public int getPackedLevels() {
        return (Integer.numberOfTrailingZeros(this.width) << 16) | (Integer.numberOfTrailingZeros(this.height));
    }
}