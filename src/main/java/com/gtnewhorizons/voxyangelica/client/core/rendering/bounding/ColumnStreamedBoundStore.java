package com.gtnewhorizons.voxyangelica.client.core.rendering.bounding;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.client.core.rendering.util.UploadStream;
import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongIterators;

import java.util.function.Supplier;

//This is a render subsystem, its very simple in what it does
// it renders an AABB around loaded chunks, thats it
public class ColumnStreamedBoundStore implements IBoundStore {
    private static final int INIT_MAX_CHUNK_COUNT = 1<<12;
    private GlBuffer chunkPosBuffer = new GlBuffer(INIT_MAX_CHUNK_COUNT*8);//Stored as ivec2
    private int count;

    //The upstream implementation iterates sodium's ready-chunk-tracker; on 1.7.10 the
    //integration layer injects the iterator of currently-loaded chunk columns
    //(packed as (x & 0xFFFFFFFFL) | (z & 0xFFFFFFFFL) << 32).
    private static Supplier<LongIterator> readyChunkColumns = () -> LongIterators.EMPTY_ITERATOR;

    public static void setReadyChunkColumns(Supplier<LongIterator> provider) {
        ColumnStreamedBoundStore.readyChunkColumns = provider;
    }

    public ColumnStreamedBoundStore() {
    }

    //Bind and render, changing as little gl state as possible so that the caller may configure how it wants to render
    @Override
    public void preRender(Viewport<?> viewport) {
        final float renderDistance = IBoundStore.getRenderDistanceBlocks();//In blocks
        {
            long addr = UploadStream.INSTANCE.uploadTo(this.chunkPosBuffer);
            this.count = findEmitBoundingChunks(viewport, renderDistance, (int) (this.chunkPosBuffer.size() / 8), addr);
            UploadStream.INSTANCE.commit();
        }
        if (this.count<0) {
            this.chunkPosBuffer.free();//Destroy old
            var chunkPoss = new MemoryBuffer((-this.count) * 8L);
            this.count = findEmitBoundingChunks(viewport, renderDistance, -this.count, chunkPoss.address);
            if (this.count<0) {
                chunkPoss.free();
                throw new IllegalStateException("Not sure how this is possible, should have exact capacity. badness: " + this.count);
            }
            this.chunkPosBuffer = new GlBuffer(chunkPoss);//Setup new buffer with the new data
            chunkPoss.free();
        }
    }

    private static void putPos(long ptr, long pos) {
        pos = IBoundStore.transformBeforeStore(pos);
        UnsafeUtil.memPutInt(ptr, (int)(pos&0xFFFFFFFFL)); ptr += 4;
        UnsafeUtil.memPutInt(ptr, (int)((pos>>>32)&0xFFFFFFFFL));
    }

    public void free() {
        this.chunkPosBuffer.free();
    }


    private static int findEmitBoundingChunks(Viewport<?> viewport, float searchDistance, int capacity, long writePtr) {
        if (capacity == -1) {
            writePtr = 0;
            capacity = Integer.MAX_VALUE;
        }
        int by = (int)Math.floor(viewport.cameraY);
        float fy = (float) (viewport.cameraY - (int)viewport.cameraY);


        //Inclusive
        int mincy = by>>4;
        int maxcy = by>>4;
        {
            while (testYPos(by, fy, mincy, searchDistance)) {
                mincy--;
            }
            mincy++;
            while (testYPos(by, fy, maxcy, searchDistance)) {
                maxcy++;
            }
            maxcy--;
        }

        int count = 0;
        var iter = ColumnStreamedBoundStore.readyChunkColumns.get();
        while (iter.hasNext()) {
            long column = iter.nextLong();
            //Emit column
            for (int cy = mincy + 1; cy < maxcy; cy++) {
                if (count++ < capacity && writePtr != 0) {
                    putPos(writePtr, IBoundStore.asSectionPos(chunkColumnX(column), cy, chunkColumnZ(column)));
                    writePtr += 8;
                }
            }
        }

        if (count>capacity) {
            return -count;
        }
        return count;
    }

    private static int chunkColumnX(long column) {
        return (int) (column & 0xFFFFFFFFL);
    }

    private static int chunkColumnZ(long column) {
        return (int) (column >> 32);
    }

    private static boolean testYPos(int by, float fy, int cy, float d) {
        int ry =  cy*16-by;
        float dy = (float)nearestToZero(ry - 1, ry + 17) - fy;
        return Math.abs(dy) < d;
    }

    private static int nearestToZero(int min, int max) {
        int clamped = 0;
        if (min > 0) {
            clamped = min;
        }

        if (max < 0) {
            clamped = max;
        }

        return clamped;
    }

    @Override
    public GlBuffer getBuffer() {
        return this.chunkPosBuffer;
    }

    @Override
    public int getCount() {
        return this.count;
    }
}