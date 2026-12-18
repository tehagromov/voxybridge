package com.gtnewhorizons.voxyangelica.client.core.gl.shader;

import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.ARBComputeShader;

public enum ShaderType {
    VERTEX(GL20.GL_VERTEX_SHADER),
    FRAGMENT(GL20.GL_FRAGMENT_SHADER),
    COMPUTE(ARBComputeShader.GL_COMPUTE_SHADER),
    MESH(0x9559 /* GL_MESH_SHADER_NV */),
    TASK(0x955A /* GL_TASK_SHADER_NV */);
    public final int gl;
    ShaderType(int glEnum) {
        gl = glEnum;
    }
}