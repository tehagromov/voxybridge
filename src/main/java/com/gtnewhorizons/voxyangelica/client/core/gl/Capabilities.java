package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.client.core.gl.shader.ShaderType;
import com.gtnewhorizons.voxyangelica.common.Logger;

import java.util.Locale;

import org.lwjgl.opengl.ARBShaderStorageBufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GLContext;

import static org.lwjgl.opengl.NVXGpuMemoryInfo.GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX;
import static org.lwjgl.opengl.NVXGpuMemoryInfo.GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX;
import static org.lwjgl.opengl.NVXGpuMemoryInfo.GL_GPU_MEMORY_INFO_TOTAL_AVAILABLE_MEMORY_NVX;

public class Capabilities {

    public static final Capabilities INSTANCE = new Capabilities();

    public final boolean repFragTest;
    public final boolean meshShaders;
    public final boolean INT64_t;
    public final long ssboMaxSize;
    public final int ssboBindingAlignment;
    public final boolean isMesa;
    public final boolean canQueryGpuMemory;
    public final long totalDedicatedMemory;//Bytes, dedicated memory
    public final long totalDynamicMemory;//Bytes, total allocation memory - dedicated memory
    public final boolean compute;
    public final boolean indirectParameters;
    public final boolean isIntel;
    public final boolean subgroup;
    public final boolean sparseBuffer;
    public final boolean isNvidia;
    public final boolean isAmd;
    public final boolean nvBarryCoords;
    public final boolean hasBrokenDepthSampler;

    public Capabilities() {
        var cap = GLContext.getCapabilities();
        this.sparseBuffer = cap.GL_ARB_sparse_buffer;
        this.compute = cap.GL_ARB_compute_shader;
        this.indirectParameters = false;//glMultiDrawElementsIndirectCountARB is GL4.6, not present in lwjgl2
        this.repFragTest = false;
        this.meshShaders = false;
        this.canQueryGpuMemory = cap.GL_NVX_gpu_memory_info;
        this.INT64_t = this.compute && testShaderCompilesOk(ShaderType.COMPUTE, "#version 430\n#extension GL_ARB_gpu_shader_int64 : require\nlayout(local_size_x=32) in;\nvoid main() {\n    uint64_t a = 1234;\n}\n");
        this.subgroup = false;

        this.ssboMaxSize = GL32.glGetInteger64(ARBShaderStorageBufferObject.GL_MAX_SHADER_STORAGE_BLOCK_SIZE);
        this.ssboBindingAlignment = GL11.glGetInteger(ARBShaderStorageBufferObject.GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT);

        this.isMesa = GL11.glGetString(GL11.GL_VERSION).toLowerCase(Locale.ROOT).contains("mesa");
        var vendor = GL11.glGetString(GL11.GL_VENDOR).toLowerCase(Locale.ROOT);
        this.isIntel = vendor.contains("intel");
        this.isNvidia = vendor.contains("nvidia");
        this.isAmd = vendor.contains("amd") || vendor.contains("radeon");

        if (this.canQueryGpuMemory) {
            this.totalDedicatedMemory = GL32.glGetInteger64(GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX) * 1024;//Since its in Kb
            this.totalDynamicMemory = (GL32.glGetInteger64(GL_GPU_MEMORY_INFO_TOTAL_AVAILABLE_MEMORY_NVX) * 1024) - this.totalDedicatedMemory;//Since its in Kb
        } else {
            this.totalDedicatedMemory = -1;
            this.totalDynamicMemory = -1;
        }

        this.nvBarryCoords = false;

        this.hasBrokenDepthSampler = false;
    }

    public static void init() {
    }

    private static boolean testShaderCompilesOk(ShaderType type, String src) {
        int shader = GL20.glCreateShader(type.gl);
        GL20.glShaderSource(shader, src);
        GL20.glCompileShader(shader);
        int result = GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS);
        GL20.glDeleteShader(shader);

        return result == 1;
    }

    public long getFreeDedicatedGpuMemory() {
        if (!this.canQueryGpuMemory) {
            throw new IllegalStateException("Cannot query gpu memory, missing extension");
        }
        return GL32.glGetInteger64(GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX) * 1024;//Since its in Kb
    }

    //TODO: add gpu eviction tracking
}