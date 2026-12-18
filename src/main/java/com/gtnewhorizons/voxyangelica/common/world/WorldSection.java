package com.gtnewhorizons.voxyangelica.common.world;

import java.util.Arrays;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

//Represents a loaded world section at a specific detail level
//holds a 32x32x32 region of detail
public final class WorldSection {
    public static final int SECTION_VOLUME = 32 * 32 * 32;
    public static final boolean VERIFY_WORLD_SECTION_EXECUTION = Boolean.getBoolean("verifyWorldSectionExecution");

    //TODO: should make it dynamically adjust the size allowance based on memory pressure/WorldSection allocation rate (e.g. is it doing a world import)
    private static final int ARRAY_REUSE_CACHE_SIZE = 400;
    private static final AtomicInteger ARRAY_REUSE_CACHE_COUNT = new AtomicInteger(0);
    private static final ConcurrentLinkedDeque<long[]> ARRAY_REUSE_CACHE = new ConcurrentLinkedDeque<>();

    public final int lvl;
    public final int x;
    public final int y;
    public final int z;
    public final long key;

    //Serialized states
    long metadata;
    long[] data = null;
    private final AtomicInteger nonEmptyBlockCount = new AtomicInteger();//Note: only needed for level 0 sections
    private final AtomicInteger nonEmptyChildren = new AtomicInteger();

    final ActiveSectionTracker tracker;
    final AtomicBoolean inSaveQueue = new AtomicBoolean();
    final AtomicBoolean isDirty = new AtomicBoolean();

    //When the first bit is set it means its loaded
    @SuppressWarnings("all")
    private final AtomicInteger atomicState = new AtomicInteger(1);

    WorldSection(int lvl, int x, int y, int z, ActiveSectionTracker tracker) {
        this.lvl = lvl;
        this.x = x;
        this.y = y;
        this.z = z;
        this.key = WorldEngine.getWorldSectionId(lvl, x, y, z);
        this.tracker = tracker;

        this.data = ARRAY_REUSE_CACHE.poll();
        if (this.data == null) {
            this.data = new long[32 * 32 * 32];
        } else {
            ARRAY_REUSE_CACHE_COUNT.decrementAndGet();
        }
    }

    void primeForReuse() {
        this.atomicState.set(1);
    }

    public long[] _unsafeGetRawDataArray() {
        return this.data;
    }

    @Override
    public int hashCode() {
        return ((x * 1235641 + y) * 8127451 + z) * 918267913 + lvl;
    }

    public boolean tryAcquire() {
        int prev, next;
        do {
            prev = this.atomicState.get();
            if ((prev & 1) == 0) {
                //The object has been release so early exit
                return false;
            }
            next = prev + 2;
        } while (!this.atomicState.compareAndSet(prev, next));
        return (next & 1) != 0;
    }

    public int acquire() {
        return this.acquire(1);
    }

    public int acquire(int count) {
        int state = this.atomicState.getAndAdd(count << 1) + (count << 1);
        if ((state & 1) == 0) {
            throw new IllegalStateException("Tried to acquire unloaded section: " + WorldEngine.pprintPos(this.key) + " obj: " + System.identityHashCode(this));
        }
        return state >> 1;
    }

    public int getRefCount() {
        return this.atomicState.get() >> 1;
    }

    public int release() {
        return release(true, 0);
    }

    public static int RELEASE_HINT_POSSIBLE_REUSE = 1;

    //Unload but specify possible reuse hints
    public int release(int hints) {
        return release(true, hints);
    }

    int release(boolean unload, int hints) {
        int state = this.atomicState.getAndAdd(-2) - 2;
        if (state < 1) {
            throw new IllegalStateException("Section got into an invalid state");
        }
        if ((state & 1) == 0) {
            throw new IllegalStateException("Tried releasing a freed section");
        }
        if ((state >> 1) == 0 && unload) {
            if (this.tracker != null) {
                this.tracker.tryUnload(this, hints);
            } else {
                //This should _ONLY_ ever happen when its an untracked section
                if (this.trySetFreed()) {
                    this._releaseArray();
                }
            }
        }
        return state >> 1;
    }

    //Returns true on success, false on failure
    boolean trySetFreed() {
        while (true) {
            int cur = this.atomicState.get();
            if (cur == 1) {
                if (this.isDirty.get() || this.inSaveQueue.get()) {
                    throw new IllegalStateException("Section freed while marked as dirty or in the save queue: " + (this.isDirty.get() ? "dirty, " : "") + (this.inSaveQueue.get() ? "saveQueue" : ""));
                }
                if (this.atomicState.compareAndSet(1, 0)) {
                    return true;
                }
            } else {
                if ((cur & 1) == 0 && cur != 0) {
                    throw new IllegalStateException("Section marked as free but has refs");
                }
                return false;
            }
        }
    }

    void _releaseArray() {
        if (VERIFY_WORLD_SECTION_EXECUTION && this.data == null) {
            throw new IllegalStateException();
        }
        if (ARRAY_REUSE_CACHE_COUNT.get() < ARRAY_REUSE_CACHE_SIZE) {
            ARRAY_REUSE_CACHE.add(this.data);
            ARRAY_REUSE_CACHE_COUNT.incrementAndGet();
        }
        this.data = null;
    }

    public void assertNotFree() {
        if (VERIFY_WORLD_SECTION_EXECUTION) {
            if ((this.atomicState.get() & 1) == 0) {
                throw new IllegalStateException();
            }
        }
    }

    public static int getIndex(int x, int y, int z) {
        final int M = (1 << 5) - 1;
        if (VERIFY_WORLD_SECTION_EXECUTION) {
            if (x < 0 || x > M || y < 0 || y > M || z < 0 || z > M) {
                throw new IllegalArgumentException("Out of bounds: " + x + ", " + y + ", " + z);
            }
        }
        return ((y & M) << 10) | ((z & M) << 5) | (x & M);
    }

    public long set(int x, int y, int z, long id) {
        int idx = getIndex(x, y, z);
        long old = this.data[idx];
        this.data[idx] = id;
        return old;
    }

    //Generates a copy of the data array, this is to help with atomic operations like rendering
    public long[] copyData() {
        this.assertNotFree();
        return Arrays.copyOf(this.data, this.data.length);
    }

    public void copyDataTo(long[] cache) {
        copyDataTo(cache, 0);
    }

    public void copyDataTo(long[] cache, int dstOffset) {
        this.assertNotFree();
        if ((cache.length - dstOffset) < this.data.length) throw new IllegalArgumentException();
        System.arraycopy(this.data, 0, cache, dstOffset, this.data.length);
    }

    public static int getChildIndex(int x, int y, int z) {
        return (x & 1) | ((y & 1) << 2) | ((z & 1) << 1);
    }

    public byte getNonEmptyChildren() {
        return (byte) this.nonEmptyChildren.get();
    }

    //Updates this.nonEmptyChildren atomically with respect to the child passed in
    //returns 0 if no change, 1 if it just updated and didnt do a major state change, 2 if it was a major state change (something -> nothing, nothing -> something)
    public int updateEmptyChildState(WorldSection child) {
        int childIdx = getChildIndex(child.x, child.y, child.z);
        int msk = 1 << childIdx;
        int prev, next;
        do {
            prev = this.nonEmptyChildren.get();
            next = (prev & (~msk)) | (child.getNonEmptyChildren() != 0 ? msk : 0);
        } while (!this.nonEmptyChildren.compareAndSet(prev, next));

        return ((prev != 0) ^ (next != 0)) ? 2 : (prev != next ? 1 : 0);
    }

    public int getNonEmptyBlockCount() {
        return this.nonEmptyBlockCount.get();
    }

    public int addNonEmptyBlockCount(int delta) {
        int count = this.nonEmptyBlockCount.getAndAdd(delta) + delta;
        if (VERIFY_WORLD_SECTION_EXECUTION) {
            if (count < 0) {
                throw new IllegalStateException("Count is negative!");
            }
        }
        return count;
    }

    public boolean updateLvl0State() {
        if (VERIFY_WORLD_SECTION_EXECUTION) {
            if (this.lvl != 0) {
                throw new IllegalStateException("Tried updating a level 0 lod when its not level 0: " + WorldEngine.pprintPos(this.key));
            }
        }
        int prev, next;
        do {
            prev = this.nonEmptyChildren.get();
            next = this.nonEmptyBlockCount.get() == 0 ? 0 : 0xFF;
        } while (!this.nonEmptyChildren.compareAndSet(prev, next));
        return prev != next;
    }

    public void _unsafeSetNonEmptyChildren(byte nonEmptyChildren) {
        this.nonEmptyChildren.set(nonEmptyChildren);
    }

    public static WorldSection _createRawUntrackedUnsafeSection(int lvl, int x, int y, int z) {
        return new WorldSection(lvl, x, y, z, null);
    }

    public void markDirty() {
        this.isDirty.set(true);
    }

    public boolean exchangeIsInSaveQueue(boolean state) {
        return this.inSaveQueue.getAndSet(state) == !state;
    }

    //Should only be called by the saving service
    public boolean setNotDirty() {
        return this.isDirty.getAndSet(false);
    }

    public boolean shouldSave() {
        return this.isDirty.get() && !this.inSaveQueue.get();
    }

    public boolean isFreed() {
        return (this.atomicState.get() & 1) == 0;
    }
}