package com.gtnewhorizons.voxyangelica.client.core.util;

import com.gtnewhorizons.voxyangelica.common.util.TrackedObject;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;

import java.util.function.IntFunction;

public class ExpandingObjectAllocationList<T> extends TrackedObject {
    private final IntFunction<T[]> alloc;
    private final int maxSize;
    private T[] data;
    private final IntArrayFIFOQueue freeIndices = new IntArrayFIFOQueue();
    private int count;

    public ExpandingObjectAllocationList(IntFunction<T[]> alloc, int lengthMask) {
        this.alloc = alloc;
        this.maxSize = lengthMask + 1;
        this.data = alloc.apply(countOf(lengthMask));
    }

    private static int countOf(int lengthMask) {
        int size = 16;
        while (size <= lengthMask) {
            size <<= 1;
        }
        return size;
    }

    public int put(T value) {
        this.assertNotFreed();
        if (!this.freeIndices.isEmpty()) {
            int index = this.freeIndices.dequeueInt();
            this.data[index] = value;
            this.count++;
            return index;
        }
        if (this.count >= this.maxSize) {
            throw new IllegalStateException("Allocation list is full, max size: " + this.maxSize);
        }
        int index = this.count++;
        if (index >= this.data.length) {
            int newLength = Math.min(this.data.length * 2, this.maxSize);
            T[] newData = this.alloc.apply(newLength);
            System.arraycopy(this.data, 0, newData, 0, this.data.length);
            this.data = newData;
        }
        this.data[index] = value;
        return index;
    }

    public T get(int index) {
        this.assertNotFreed();
        return this.data[index];
    }

    public void release(int index) {
        this.assertNotFreed();
        this.data[index] = null;
        this.freeIndices.enqueue(index);
        this.count--;
    }

    public int count() {
        return this.count;
    }

    @Override
    public void free() {
        this.free0();
        this.data = null;
    }
}