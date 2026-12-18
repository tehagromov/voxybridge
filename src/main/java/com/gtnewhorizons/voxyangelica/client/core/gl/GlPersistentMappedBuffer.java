package com.gtnewhorizons.voxyangelica.client.core.gl;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;

import java.nio.ByteBuffer;

import org.lwjgl.MemoryUtil;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBMapBufferRange;
import org.lwjgl.opengl.GL15;

import static org.lwjgl.opengl.ARBMapBufferRange.GL_MAP_FLUSH_EXPLICIT_BIT;
import static org.lwjgl.opengl.ARBMapBufferRange.GL_MAP_READ_BIT;
import static org.lwjgl.opengl.ARBMapBufferRange.GL_MAP_UNSYNCHRONIZED_BIT;
import static org.lwjgl.opengl.ARBMapBufferRange.GL_MAP_WRITE_BIT;
import static org.lwjgl.opengl.ARBBufferStorage.GL_CLIENT_STORAGE_BIT;
import static org.lwjgl.opengl.ARBBufferStorage.GL_MAP_COHERENT_BIT;
import static org.lwjgl.opengl.ARBBufferStorage.GL_MAP_PERSISTENT_BIT;
import static org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.glDeleteBuffers;

public class GlPersistentMappedBuffer extends TrackedObject {
    public final int id;
    private final long size;
    private final long addr;
    public GlPersistentMappedBuffer(long size, int flags) {
        this.id = GL15.glGenBuffers();
        this.size = size;
        GL15.glBindBuffer(GL_ARRAY_BUFFER, this.id);
        ARBBufferStorage.glBufferStorage(GL_ARRAY_BUFFER, size, GL_MAP_PERSISTENT_BIT | (flags & (GL_MAP_COHERENT_BIT | GL_MAP_WRITE_BIT | GL_MAP_READ_BIT | GL_CLIENT_STORAGE_BIT)));
        ByteBuffer buf = ARBMapBufferRange.glMapBufferRange(GL_ARRAY_BUFFER, 0, size, (flags & (GL_MAP_WRITE_BIT | GL_MAP_READ_BIT | GL_MAP_UNSYNCHRONIZED_BIT | GL_MAP_FLUSH_EXPLICIT_BIT)) | GL_MAP_PERSISTENT_BIT, null);
        this.addr = MemoryUtil.getAddress(buf);
    }

    @Override
    public void free() {
        this.free0();
        GL15.glBindBuffer(GL_ARRAY_BUFFER, this.id);
        GL15.glUnmapBuffer(GL_ARRAY_BUFFER);
        glDeleteBuffers(this.id);
    }

    public long size() {
        return this.size;
    }

    public long addr() {
        return this.addr;
    }

    public GlPersistentMappedBuffer name(String name) {
        return GlDebug.name(name, this);
    }
}