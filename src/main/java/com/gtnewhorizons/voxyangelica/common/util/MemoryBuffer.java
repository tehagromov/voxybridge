package com.gtnewhorizons.voxyangelica.common.util;

import java.nio.ByteBuffer;

public class MemoryBuffer {
    public final long address;
    public final long size;
    private final boolean freeable;
    private final boolean tracked;
    private boolean freed;

    public MemoryBuffer(long size) {
        this(true, UnsafeUtil.memAlloc(size), size, true);
    }

    private MemoryBuffer(boolean track, long address, long size, boolean freeable) {
        this.address = address;
        this.size = size;
        this.freeable = freeable;
        this.tracked = track;
    }

    public void cpyTo(long dst) {
        this.assertNotFreed();
        UnsafeUtil.memcpy(this.address, dst, this.size);
    }

    public MemoryBuffer cpyFrom(long src) {
        this.assertNotFreed();
        UnsafeUtil.memcpy(src, this.address, this.size);
        return this;
    }

    public void free() {
        this.assertNotFreed();
        if (!this.freeable) {
            throw new IllegalArgumentException("Tried to free unfreeable buffer");
        }
        this.freed = true;
        UnsafeUtil.memFree(this.address);
    }

    public MemoryBuffer copy() {
        MemoryBuffer copy = new MemoryBuffer(this.size);
        this.cpyTo(copy.address);
        return copy;
    }

    //Creates a new MemoryBuffer, defunking this buffer and sets the size to be a subsize of the current size
    public MemoryBuffer subSize(long size) {
        if (size > this.size || size <= 0) {
            throw new IllegalArgumentException("Requested size larger than current size, or less than 0, requested: " + size + " capacity: " + this.size);
        }
        this.freed = true;
        return new MemoryBuffer(this.tracked, this.address, size, this.freeable);
    }

    public MemoryBuffer zero() {
        UnsafeUtil.memSet(this.address, this.size, (byte) 0);
        return this;
    }

    public byte[] asByteArray() {
        this.assertNotFreed();
        return UnsafeUtil.readBytes(this.address, (int) this.size);
    }

    public ByteBuffer asByteBuffer() {
        this.assertNotFreed();
        return UnsafeUtil.newDirectByteBuffer(this.address, (int) this.size);
    }

    public static MemoryBuffer createUntrackedRawFrom(long address, long size) {
        return new MemoryBuffer(false, address, size, true);
    }

    public static MemoryBuffer createUntrackedUnfreeableRawFrom(long address, long size) {
        return new MemoryBuffer(false, address, size, false);
    }

    public MemoryBuffer createUntrackedUnfreeableReference() {
        return new MemoryBuffer(false, this.address, this.size, false);
    }

    public void assertNotFreed() {
        if (this.freed) {
            throw new IllegalStateException("Object " + this + " should not be free, but is");
        }
    }

    public boolean isFreed() {
        return this.freed;
    }
}