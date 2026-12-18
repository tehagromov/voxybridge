package com.gtnewhorizons.voxyangelica.client.core.gl.shader;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlDebug;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlTexture;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.lwjgl.opengl.ARBShaderStorageBufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

import static org.lwjgl.opengl.GL11.GL_TEXTURE_2D;

public class AutoBindingShader extends Shader {

    private static final class BufferBinding {
        final int target;
        final int index;
        final GlBuffer buffer;
        final long offset;
        final long size;
        BufferBinding(int target, int index, GlBuffer buffer, long offset, long size) {
            this.target = target;
            this.index = index;
            this.buffer = buffer;
            this.offset = offset;
            this.size = size;
        }
    }
    private static final class TextureBinding {
        final int unit;
        final int sampler;
        final GlTexture texture;
        TextureBinding(int unit, int sampler, GlTexture texture) {
            this.unit = unit;
            this.sampler = sampler;
            this.texture = texture;
        }
    }

    private final Map<String, String> defines;
    private final List<BufferBinding> bindings = new ArrayList<>();
    private final List<TextureBinding> textureBindings = new ArrayList<>();

    private boolean rebuild = true;

    AutoBindingShader(Shader.Builder<AutoBindingShader> builder, int program) {
        super(program);
        this.defines = builder.defines;
    }

    public AutoBindingShader name(String name) {
        return GlDebug.name(name, this);
    }

    public AutoBindingShader ssboIf(String define, GlBuffer buffer) {
        if (this.defines.containsKey(define)) {
            return this.ssbo(define, buffer);
        }
        return this;
    }

    public AutoBindingShader ssbo(int index, GlBuffer binding) {
        return this.ssbo(index, binding, 0);
    }

    public AutoBindingShader ssbo(String define, GlBuffer binding) {
        return this.ssbo(Integer.parseInt(this.defines.get(define)), binding, 0);
    }

    public AutoBindingShader ssbo(int index, GlBuffer buffer, long offset) {
        this.insertOrReplaceBinding(new BufferBinding(ARBShaderStorageBufferObject.GL_SHADER_STORAGE_BUFFER, index, buffer, offset, -1));
        return this;
    }

    public AutoBindingShader ubo(String define, GlBuffer buffer) {
        return this.ubo(Integer.parseInt(this.defines.get(define)), buffer);
    }

    public AutoBindingShader ubo(int index, GlBuffer buffer) {
        return this.ubo(index, buffer, 0);
    }

    public AutoBindingShader ubo(int index, GlBuffer buffer, long offset) {
        this.insertOrReplaceBinding(new BufferBinding(GL31_UBO, index, buffer, offset, -1));
        return this;
    }

    private void insertOrReplaceBinding(BufferBinding binding) {
        this.rebuild = true;

        //Check if there is already a binding at the index with the target, if so, replace it
        for (int i = 0; i < this.bindings.size(); i++) {
            var entry = this.bindings.get(i);
            if (entry.target == binding.target && entry.index == binding.index) {
                this.bindings.set(i, binding);
                return;
            }
        }

        //Else add the new binding
        this.bindings.add(binding);
    }

    public AutoBindingShader texture(String define, GlTexture texture) {
        return this.texture(define, -1, texture);
    }

    public AutoBindingShader texture(String define, int sampler, GlTexture texture) {
        return this.texture(Integer.parseInt(this.defines.get(define)), sampler, texture);
    }

    public AutoBindingShader texture(int unit, int sampler, GlTexture texture) {
        this.rebuild = true;

        for (int i = 0; i < this.textureBindings.size(); i++) {
            var entry = this.textureBindings.get(i);
            if (entry.unit == unit) {
                this.textureBindings.set(i, new TextureBinding(unit, sampler, texture));
                return this;
            }
        }

        this.textureBindings.add(new TextureBinding(unit, sampler, texture));
        return this;
    }

    @Override
    public void bind() {
        super.bind();
        if (!this.bindings.isEmpty()) {
            for (var binding : this.bindings) {
                binding.buffer.assertNotFreed();
                if (binding.offset == 0 && binding.size == -1) {
                    GL30.glBindBufferBase(binding.target, binding.index, binding.buffer.id);
                } else {
                    GL30.glBindBufferRange(binding.target, binding.index, binding.buffer.id, binding.offset, binding.size);
                }
            }
        }
        if (!this.textureBindings.isEmpty()) {
            for (var binding : this.textureBindings) {
                if (binding.texture != null) {
                    binding.texture.assertNotFreed();
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + binding.unit);
                    GL11.glBindTexture(GL_TEXTURE_2D, binding.texture.id);
                }
                if (binding.sampler != -1) {
                    GL33.glBindSampler(binding.unit, binding.sampler);
                }
            }
        }
    }

    private static final int GL31_UBO = 0x8A11 /* GL_UNIFORM_BUFFER */;
}