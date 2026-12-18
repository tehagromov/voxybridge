package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.core.gl.Capabilities;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;
import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;

import java.nio.FloatBuffer;
import java.util.List;

import static org.lwjgl.opengl.GL11.GL_LINEAR;
import static org.lwjgl.opengl.GL11.GL_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NEAREST_MIPMAP_NEAREST;
import static org.lwjgl.opengl.GL11.GL_NONE;
import static org.lwjgl.opengl.GL11.GL_RGBA8;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_S;
import static org.lwjgl.opengl.GL11.GL_TEXTURE_WRAP_T;
import static org.lwjgl.opengl.GL11.glBindTexture;
import static org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE;
import static org.lwjgl.opengl.GL13.GL_TEXTURE0;
import static org.lwjgl.opengl.GL13.GL_TEXTURE1;
import static org.lwjgl.opengl.GL13.GL_TEXTURE2;
import static org.lwjgl.opengl.GL13.GL_TEXTURE3;
import static org.lwjgl.opengl.GL13.glActiveTexture;
import static org.lwjgl.opengl.GL14.GL_TEXTURE_COMPARE_MODE;
import static org.lwjgl.opengl.GL15.GL_READ_WRITE;
import static org.lwjgl.opengl.GL20.glUniformMatrix4;
import static org.lwjgl.opengl.GL33.glBindSampler;
import static org.lwjgl.opengl.GL33.glDeleteSamplers;
import static org.lwjgl.opengl.GL33.glGenSamplers;
import static org.lwjgl.opengl.GL33.glSamplerParameteri;
import static org.lwjgl.opengl.GL42.glBindImageTexture;
import static org.lwjgl.opengl.GL43.glDispatchCompute;

public class SSAO {
    public static enum SSAOMode {
        AUTO,
        BASIC,
        BETTER,
        BEST,
        OFF
    }

    public static SSAO createSSAO(RenderProperties properties, SSAOMode mode) {
        if (mode == SSAOMode.BASIC) {
            return new SSAO(properties);
        } else if (mode == SSAOMode.BETTER) {
            return new SSAO(properties, true, 12);
        } else if (mode == SSAOMode.BEST) {
            return new SSAO(properties, true, 24);
        } else if (mode == SSAOMode.OFF) {
            //Pure passthrough: copy the LoD colour, pin alpha=1, no AO
            //darkening at all. Fixes the "everything grey" wash where
            //computeAO multiplies most of the frame down to ~nothing.
            return new SSAO(properties, false, 0, true);
        } else if (mode == SSAOMode.AUTO) {
            if (Capabilities.INSTANCE.canQueryGpuMemory) {
                if (Capabilities.INSTANCE.totalDedicatedMemory < 2_500_000_000L) {
                    return createSSAO(properties, SSAOMode.BASIC);
                } else if (Capabilities.INSTANCE.totalDedicatedMemory < 7_000_000_000L) {
                    return createSSAO(properties, SSAOMode.BETTER);
                } else {
                    return createSSAO(properties, SSAOMode.BEST);
                }
            } else {
                if (Capabilities.INSTANCE.isAmd) {
                    return createSSAO(properties, SSAOMode.BETTER);
                } else {
                    return createSSAO(properties, SSAOMode.BASIC);
                }
            }
        } else {
            throw new IllegalArgumentException();
        }
    }

    private static final FloatBuffer SCRATCH = BufferUtils.createFloatBuffer(16);
    private static final Matrix4f SCRATCH_MATRIX = new Matrix4f();

    private final Shader ssaoCompute;
    private final boolean isBetterSSAO;
    private final boolean isPassthrough;
    private final int spp;

    private final int depthSampler;

    public SSAO(RenderProperties properties) {
        this(properties, false, 0, false);
    }

    public SSAO(RenderProperties properties, boolean betterSSAO, int samples) {
        this(properties, betterSSAO, samples, false);
    }

    public SSAO(RenderProperties properties, boolean betterSSAO, int samples, boolean passthrough) {
        var builder = Shader.make()
                .apply(properties::apply)
                .add(ShaderType.COMPUTE, "voxy:post/ssao.comp");

        this.spp = samples;

        boolean useConstArray = true;

        this.isBetterSSAO = betterSSAO;
        this.isPassthrough = passthrough;
        if (passthrough) {
            builder.define("PASSTHROUGH");
        } else if (betterSSAO) {
            builder.define("BETTER_SSAO")
                    .defineIf("SSAO_STEPS", samples != 0, samples)
                    .defineIf("USE_GENERATED_SAMPLE_POINTS", useConstArray);

            if (useConstArray) {
                String array = "";
                for (int i = 0; i < samples; i++) {
                    array += "vec2(";
                    float a = (((float) i) + 0.5f) * (1.0f / samples);

                    float base = (float) (i * (1.0 / 1.6180339887) + 0.5);
                    float r = (float) Math.sqrt(base % 1);
                    float theta = a * 6.2831853f;

                    array += (float) (r * Math.cos(theta));
                    array += "f, ";
                    array += (float) (r * Math.sin(theta));
                    array += "f)";
                    if (i != samples - 1) {
                        array += ", ";
                    }
                }
                builder.replace("%%CONST_ARRAY%%", array);
            }
        }

        this.ssaoCompute = builder.compile();

        this.depthSampler = glGenSamplers();
        if (this.isBetterSSAO) {
            glSamplerParameteri(this.depthSampler, GL_TEXTURE_MIN_FILTER, GL_NEAREST_MIPMAP_NEAREST);
            glSamplerParameteri(this.depthSampler, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        } else {
            glSamplerParameteri(this.depthSampler, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glSamplerParameteri(this.depthSampler, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        }
        glSamplerParameteri(this.depthSampler, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        glSamplerParameteri(this.depthSampler, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glSamplerParameteri(this.depthSampler, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    }

    public void computeSSAO(Viewport<?> viewport, GlTexture colourOut, GlTexture colourIn, GlTexture baseDepthTex, int sourceDepthTexture) {
        this.ssaoCompute.bind();

        if (this.isBetterSSAO) {
            uniformMatrix(4, viewport.projection);
            uniformMatrix(5, viewport.projection.invert(SCRATCH_MATRIX));
            uniformMatrix(6, viewport.modelView);
            uniformMatrix(7, viewport.vanillaProjection.invert(SCRATCH_MATRIX));
        } else {
            uniformMatrix(3, viewport.MVP);
            uniformMatrix(4, viewport.MVP.invert(SCRATCH_MATRIX));
        }

        glBindImageTexture(0, colourOut.id, 0, false, 0, GL_READ_WRITE, GL_RGBA8);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, colourIn.id);
        glBindSampler(1, 0);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, baseDepthTex.id);
        glBindSampler(2, this.depthSampler);

        if (this.isBetterSSAO) {
            glActiveTexture(GL_TEXTURE3);
            glBindTexture(GL_TEXTURE_2D, sourceDepthTexture);
            glBindSampler(3, this.depthSampler);
        }

        glDispatchCompute((viewport.width + 7) / 8, (viewport.height + 7) / 8, 1);

        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindSampler(1, 0);
        glActiveTexture(GL_TEXTURE2);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindSampler(2, 0);
        glActiveTexture(GL_TEXTURE3);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindSampler(3, 0);
        glActiveTexture(GL_TEXTURE0);
    }

    private static void uniformMatrix(int location, Matrix4f matrix) {
        SCRATCH.clear();
        matrix.get(SCRATCH);
        SCRATCH.flip();
        glUniformMatrix4(location, false, SCRATCH);
    }

    public void free() {
        glDeleteSamplers(this.depthSampler);
        this.ssaoCompute.free();
    }

    public void addDebugInfo(List<String> debugLines) {
        debugLines.add("SSAO: " + (this.isPassthrough ? "off"
                : (this.isBetterSSAO ? ("new (" + this.spp + " spp)") : "basic")));
    }
}