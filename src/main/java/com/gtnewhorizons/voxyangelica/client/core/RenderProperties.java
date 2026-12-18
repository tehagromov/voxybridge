package com.gtnewhorizons.voxyangelica.client.core;

import com.gtnewhorizons.voxyangelica.client.core.gl.shader.Shader;

import static org.lwjgl.opengl.GL11.GL_GEQUAL;
import static org.lwjgl.opengl.GL11.GL_GREATER;
import static org.lwjgl.opengl.GL11.GL_LEQUAL;
import static org.lwjgl.opengl.GL11.GL_LESS;

public final class RenderProperties {
    public final boolean isZero2One;
    public final boolean isReverseZ;
    public final boolean useBlockAtlasUVs;

    public RenderProperties(boolean isZero2One, boolean isReverseZ, boolean useBlockAtlasUVs) {
        this.isZero2One = isZero2One;
        this.isReverseZ = isReverseZ;
        this.useBlockAtlasUVs = useBlockAtlasUVs;
    }

    @SuppressWarnings("unchecked")
    public <T extends Shader.Builder<J>, J extends Shader> T apply(T builder) {
        return (T) builder.defineIf("USE_ZERO_ONE_DEPTH", this.isZero2One)
                .defineIf("USE_REVERSE_Z", this.isReverseZ);
    }

    public int closerEqualDepthCompare() {
        return this.isReverseZ ? GL_GEQUAL : GL_LEQUAL;
    }

    public int closerDepthCompare() {
        return this.isReverseZ ? GL_GREATER : GL_LESS;
    }

    public int furtherDepthCompare() {
        return this.isReverseZ ? GL_LESS : GL_GREATER;
    }

    public float clearDepth() {
        return this.isReverseZ ? 0.0f : 1.0f;
    }

    public float inverseClearDepth() {
        return this.isReverseZ ? 1.0f : 0.0f;
    }

    public boolean isZero2One() {
        return this.isZero2One;
    }

    public boolean isReverseZ() {
        return this.isReverseZ;
    }

    public boolean useBlockAtlasUVs() {
        return this.useBlockAtlasUVs;
    }

    private static boolean useReverseZ() {
        //In 1.7.10/angelica reverse-z is not the default, override via system property if desired
        return System.getProperty("voxy.reverseZ", "false").equals("true");
    }

    public static RenderProperties getRenderProperties() {
        return new RenderProperties(
                true,//OpenGL is always zero-to-one
                useReverseZ(),
                false);
    }
}