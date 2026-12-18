package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

public class GlVertexArray extends TrackedObject {
    public static final int STATIC_VAO = GL30.glGenVertexArrays();
    private static final boolean STATIC_VAO_ENABLED = false;
    public final int id;
    private final List<Attribute> attributes = new ArrayList<>();
    private int stride;

    public GlVertexArray() {
        this.id = GL30.glGenVertexArrays();
    }

    @Override
    public void free() {
        this.free0();
        GL30.glDeleteVertexArrays(this.id);
    }

    public void bind() {
        GL30.glBindVertexArray(this.id);
    }

    public GlVertexArray bindBuffer(int buffer) {
        GL30.glBindVertexArray(this.id);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, buffer);
        for (Attribute attribute : this.attributes) {
            if (attribute.isInteger) {
                GL30.glVertexAttribIPointer(attribute.index, attribute.count, attribute.type, this.stride, attribute.offset);
            } else {
                GL20.glVertexAttribPointer(attribute.index, attribute.count, attribute.type, attribute.normalize, this.stride, attribute.offset);
            }
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        return this;
    }

    public GlVertexArray bindElementBuffer(int buffer) {
        GL30.glBindVertexArray(this.id);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, buffer);
        return this;
    }

    public GlVertexArray setStride(int stride) {
        this.stride = stride;
        return this;
    }

    public GlVertexArray setI(int index, int type, int count, int offset) {
        this.addIndex(index);
        GL30.glBindVertexArray(this.id);
        GL20.glEnableVertexAttribArray(index);
        this.attributes.add(new Attribute(index, count, type, offset, false, true));
        return this;
    }

    public GlVertexArray setF(int index, int type, int count, int offset) {
        return this.setF(index, type, count, false, offset);
    }

    public GlVertexArray setF(int index, int type, int count, boolean normalize, int offset) {
        this.addIndex(index);
        GL30.glBindVertexArray(this.id);
        GL20.glEnableVertexAttribArray(index);
        this.attributes.add(new Attribute(index, count, type, offset, normalize, false));
        return this;
    }

    private void addIndex(int index) {
        //No-op, tracking kept implicitly via attribute list
    }

    private static final class Attribute {
        final int index;
        final int count;
        final int type;
        final int offset;
        final boolean normalize;
        final boolean isInteger;

        Attribute(int index, int count, int type, int offset, boolean normalize, boolean isInteger) {
            this.index = index;
            this.count = count;
            this.type = type;
            this.offset = offset;
            this.normalize = normalize;
            this.isInteger = isInteger;
        }
    }
}