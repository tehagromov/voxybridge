package com.gtnewhorizons.voxyangelica.common.util;

public class ThreadLocalMemoryBuffer {
    private final ThreadLocal<MemoryBuffer> threadLocal;

    public ThreadLocalMemoryBuffer(long size) {
        this.threadLocal = ThreadLocal.withInitial(() -> new MemoryBuffer(size));
    }

    public static MemoryBuffer create(long size) {
        return new MemoryBuffer(size);
    }

    public MemoryBuffer get() {
        return this.threadLocal.get();
    }
}