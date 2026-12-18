package com.gtnewhorizons.voxyangelica.client.core.gl.shader;

import com.gtnewhorizons.voxyangelica.client.core.gl.Capabilities;
import com.gtnewhorizons.voxyangelica.client.core.gl.GlDebug;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.util.ThreadUtils;
import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class Shader extends TrackedObject {
    private final int id;
    Shader(int program) {
        id = program;
    }

    public int id() {
        return this.id;
    }

    public void bind() {
        GL20.glUseProgram(this.id);
    }

    public void free() {
        super.free0();
        GL20.glDeleteProgram(this.id);
    }

    public Shader name(String name) {
        return GlDebug.name(name, this);
    }

    public static Builder<Shader> make(IShaderProcessor... processor) {
        return makeInternal((a,b)->new Shader(b), processor);
    }

    public static Builder<AutoBindingShader> makeAuto(IShaderProcessor... processor) {
        return makeInternal(AutoBindingShader::new, processor);
    }

    static <T extends Shader> Builder<T> makeInternal(Builder.IShaderObjectConstructor<T> constructor, IShaderProcessor[] processors) {
        List<IShaderProcessor> aa = new ArrayList<>(Arrays.asList(processors));
        Collections.reverse(aa);
        IShaderProcessor applicator = (type,source)->source;
        for (IShaderProcessor processor : processors) {
            IShaderProcessor finalApplicator = applicator;
            applicator = (type, source) -> finalApplicator.process(type, processor.process(type, source));
        }
        return new Builder<>(constructor, applicator);
    }

    public static class Builder<T extends Shader> {
        interface IShaderObjectConstructor<J extends Shader> {
            J make(Builder<J> builder, int program);
        }
        final Map<String, String> defines = new HashMap<>();
        final Map<String, String> replacements = new LinkedHashMap<>();
        private final Map<ShaderType, String> sources = new HashMap<>();
        private final IShaderProcessor processor;
        private final IShaderObjectConstructor<T> constructor;
        Builder(IShaderObjectConstructor<T> constructor, IShaderProcessor processor) {
            this.constructor = constructor;
            this.processor = processor;
        }

        public Builder<T> clone() {
            var clone = new Builder<>(this.constructor, this.processor);
            clone.defines.putAll(this.defines);
            clone.sources.putAll(this.sources);
            clone.replacements.putAll(this.replacements);
            return clone;
        }

        public Builder<T> define(String name) {
            this.defines.put(name, "");
            return this;
        }

        public Builder<T> defineIf(String name, boolean condition) {
            if (condition) {
                this.defines.put(name, "");
            }
            return this;
        }

        public Builder<T> defineIf(String name, boolean condition, int value) {
            if (condition) {
                this.defines.put(name, Integer.toString(value));
            }
            return this;
        }

        public Builder<T> define(String name, int value) {
            this.defines.put(name, Integer.toString(value));
            return this;
        }

        public Builder<T> define(String name, float value) {
            this.defines.put(name, Float.toString(value)+"f");
            return this;
        }

        public Builder<T> define(String name, String value) {
            this.defines.put(name, value);
            return this;
        }

        public Builder<T> replace(String value, String replacement) {
            this.replacements.put(value, replacement);
            return this;
        }

        public Builder<T> add(ShaderType type, String id) {
            this.addSource(type, ShaderLoader.parse(id));
            return this;
        }

        public Builder<T> addSource(ShaderType type, String source) {
            this.sources.put(type, this.processor.process(type, source));
            return this;
        }

        public Builder<T> apply(Consumer<Builder<T>> applyer) {
            applyer.accept(this);
            return this;
        }

        private int compileToProgram() {
            int program = GL20.glCreateProgram();
            int[] shaders = new int[this.sources.size()];
            {
                String defs = this.defines.entrySet().stream()
                        .map(a -> "#define " + a.getKey() + " " + a.getValue() + "\n")
                        .collect(Collectors.joining());
                int i = 0;
                for (var entry : this.sources.entrySet()) {
                    String src = entry.getValue();

                    //Inject defines
                    src = src.substring(0, src.indexOf('\n') + 1)
                            + defs
                            + src.substring(src.indexOf('\n') + 1);

                    for (var replacement : this.replacements.entrySet()) {
                        src = src.replace(replacement.getKey(), replacement.getValue());
                    }

                    shaders[i++] = createShader(entry.getKey(), src);
                }
            }

            for (int i : shaders) {
                Logger.info("VOXYSHADER attach " + i + " to " + program);
                GL20.glAttachShader(program, i);
            }
            Logger.info("VOXYSHADER link " + program);
            GL20.glLinkProgram(program);
            Logger.info("VOXYSHADER linked " + program);
            for (int i : shaders) {
                GL20.glDetachShader(program, i);
                GL20.glDeleteShader(i);
            }
            printProgramLinkLog(program);
            verifyProgramLinked(program);
            return program;
        }

        public T compile() {
            this.defineIf("IS_INTEL", Capabilities.INSTANCE.isIntel);
            this.defineIf("IS_WINDOWS", ThreadUtils.isWindows);
            return this.constructor.make(this, this.compileToProgram());
        }

        private static void printProgramLinkLog(int program) {
            //NB: never pass Integer.MAX_VALUE here: LWJGL2 sizes a scratch
            //buffer by maxLength, i.e. a 2GB direct allocation per call.
            String log = GL20.glGetProgramInfoLog(program, 8192);

            if (!log.isEmpty()) {
                Logger.error(log);
            }
        }

        private static void verifyProgramLinked(int program) {
            int result = GL20.glGetProgrami(program, GL20.GL_LINK_STATUS);

            if (result != GL11.GL_TRUE) {
                throw new RuntimeException("Shader program linking failed, see log for details");
            }
        }

        private static int createShader(ShaderType type, String src) {
            Logger.info("VOXYSHADER create " + type.name() + " len=" + src.length());
            int shader = GL20.glCreateShader(type.gl);
            Logger.info("VOXYSHADER source " + type.name() + " id=" + shader);
            GL20.glShaderSource(shader, src);
            Logger.info("VOXYSHADER compile " + type.name() + " id=" + shader);
            GL20.glCompileShader(shader);
            Logger.info("VOXYSHADER compiled " + type.name() + " id=" + shader);

            String log = GL20.glGetShaderInfoLog(shader, 8192);
            Logger.info("VOXYSHADER log " + type.name() + " id=" + shader + " len=" + log.length());

            if (!log.isEmpty()) {
                Logger.warn(log);
            }

            int result = GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS);

            if (result != GL11.GL_TRUE) {
                GL20.glDeleteShader(shader);
                try {
                    FileOutputStream fos = new FileOutputStream("SHADER_DUMP.txt");
                    fos.write(src.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    fos.close();
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                throw new RuntimeException("Shader compilation failed of type " + type.name() + ", see log for details, dumped shader");
            }

            return shader;
        }
    }
}