package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBClearBufferObject;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.lwjgl.opengl.ARBSparseBuffer.GL_SPARSE_STORAGE_BIT_ARB;
import static org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE;
import static org.lwjgl.opengl.GL11.GL_UNSIGNED_INT;
import static org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.GL_DYNAMIC_DRAW;
import static org.lwjgl.opengl.GL30.GL_R32UI;
import static org.lwjgl.opengl.GL30.GL_RED_INTEGER;
import static org.lwjgl.opengl.GL15.glDeleteBuffers;

public class GlBuffer extends TrackedObject {
    public final int id;
    private final long size;
    private final int flags;

    private static int COUNT;
    private static long TOTAL_SIZE;

    public GlBuffer(long size) {
        this(size, 0);
    }

    public GlBuffer(MemoryBuffer buffer) {
        this(buffer.size, 0, false, buffer.address);
    }

    public GlBuffer(long size, boolean zero) {
        this(size, 0, zero);
    }

    public GlBuffer(long size, int flags) {
        this(size, flags, true);
    }

    public GlBuffer(long size, int flags, boolean zero) {
        this(size, flags, zero, 0);
    }

    private GlBuffer(long size, int flags, boolean zero, long data) {
        this.flags = flags;
        this.id = GL15.glGenBuffers();
        this.size = size;
        GL15.glBindBuffer(GL_ARRAY_BUFFER, this.id);
        if (data != 0) {
            GL15.glBufferData(GL_ARRAY_BUFFER, com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil.newDirectByteBuffer(data, (int) size), GL_DYNAMIC_DRAW);
        } else {
            GL15.glBufferData(GL_ARRAY_BUFFER, size, GL_DYNAMIC_DRAW);
        }
        GL15.glBindBuffer(GL_ARRAY_BUFFER, 0);
        if ((flags & GL_SPARSE_STORAGE_BIT_ARB) == 0 && zero) {
            this.zero();
        }

        COUNT++;
        TOTAL_SIZE += size;
    }

    @Override
    public void free() {
        this.free0();
        glDeleteBuffers(this.id);

        COUNT--;
        TOTAL_SIZE -= this.size;
    }

    public boolean isSparse() {
        return (this.flags & GL_SPARSE_STORAGE_BIT_ARB) != 0;
    }

    public long size() {
        return this.size;
    }

    public GlBuffer zero() {
        GL15.glBindBuffer(GL_ARRAY_BUFFER, this.id);
        if (this.canClear()) {
            ARBClearBufferObject.glClearBufferData(GL_ARRAY_BUFFER, 0x8239 /*GL_R8UI*/, GL_RED_INTEGER, GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(4));
        } else {
            GL15.glBufferData(GL_ARRAY_BUFFER, this.size, GL_DYNAMIC_DRAW);
        }
        GL15.glBindBuffer(GL_ARRAY_BUFFER, 0);
        return this;
    }

    public GlBuffer zeroRange(long offset, long size) {
        GL15.glBindBuffer(GL_ARRAY_BUFFER, this.id);
        if (this.canClear()) {
            ARBClearBufferObject.glClearBufferSubData(GL_ARRAY_BUFFER, 0x8239 /*GL_R8UI*/, offset, size, GL_RED_INTEGER, GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(4));
        } else {
            GL15.glBufferData(GL_ARRAY_BUFFER, offset + size, GL_DYNAMIC_DRAW);
        }
        GL15.glBindBuffer(GL_ARRAY_BUFFER, 0);
        return this;
    }

    public GlBuffer fill(int data) {
        GL15.glBindBuffer(GL_ARRAY_BUFFER, this.id);
        if (this.canClear()) {
            ByteBuffer buf = BufferUtils.createByteBuffer(4);
            buf.order(ByteOrder.nativeOrder()).putInt(data);
            buf.flip();
            ARBClearBufferObject.glClearBufferData(GL_ARRAY_BUFFER, GL_R32UI, GL_RED_INTEGER, GL_UNSIGNED_INT, buf);
        } else {
            GL15.glBufferData(GL_ARRAY_BUFFER, this.size, GL_DYNAMIC_DRAW);
        }
        GL15.glBindBuffer(GL_ARRAY_BUFFER, 0);
        return this;
    }

    private boolean canClear() {
        return GLContext.getCapabilities().GL_ARB_clear_buffer_object;
    }

    public static int getCount() {
        return COUNT;
    }

    public static long getTotalSize() {
        return TOTAL_SIZE;
    }

    public GlBuffer name(String name) {
        return GlDebug.name(name, this);
    }
}