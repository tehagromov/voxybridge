package com.gtnewhorizons.voxyangelica.common.world;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.voxelization.Mapper;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.StampedLock;

public final class ActiveSectionTracker {

    //Deserialize into the supplied section, returns true on success, false on failure
    public interface SectionLoader {
        int load(WorldSection section);
    }

    //Loaded section world cache
    private static final class VolatileHolder<T> {
        public final AtomicInteger preAcquireCount = new AtomicInteger();
        public final AtomicInteger postAcquireCount = new AtomicInteger();
        public volatile T obj;
    }

    private final AtomicInteger loadedSections = new AtomicInteger();
    private final Long2ObjectOpenHashMap<VolatileHolder<WorldSection>>[] loadedSectionCache;
    private final StampedLock[] locks;
    private final SectionLoader loader;

    private final int lruSize;
    private final StampedLock lruLock = new StampedLock();
    private final Long2ObjectLinkedOpenHashMap<WorldSection> lruSecondaryCache;

    public final WorldEngine engine;

    public ActiveSectionTracker(int numSlicesBits, SectionLoader loader, int cacheSize) {
        this(numSlicesBits, loader, cacheSize, null);
    }

    @SuppressWarnings("unchecked")
    public ActiveSectionTracker(int numSlicesBits, SectionLoader loader, int cacheSize, WorldEngine engine) {
        this.engine = engine;

        this.loader = loader;
        this.loadedSectionCache = new Long2ObjectOpenHashMap[1 << numSlicesBits];
        this.lruSecondaryCache = new Long2ObjectLinkedOpenHashMap<>(cacheSize);
        this.locks = new StampedLock[1 << numSlicesBits];
        this.lruSize = cacheSize;
        for (int i = 0; i < this.loadedSectionCache.length; i++) {
            this.loadedSectionCache[i] = new Long2ObjectOpenHashMap<>(1024);
            this.locks[i] = new StampedLock();
        }
    }

    public WorldSection acquire(int lvl, int x, int y, int z, boolean nullOnEmpty) {
        return this.acquire(WorldEngine.getWorldSectionId(lvl, x, y, z), nullOnEmpty);
    }

    public WorldSection acquire(long key, boolean nullOnEmpty) {
        if (this.engine != null) this.engine.lastActiveTime = System.currentTimeMillis();
        int index = this.getCacheArrayIndex(key);
        Long2ObjectOpenHashMap<VolatileHolder<WorldSection>> cache = this.loadedSectionCache[index];
        final StampedLock lock = this.locks[index];
        VolatileHolder<WorldSection> holder = null;
        boolean isLoader = false;
        WorldSection section = null;

        {
            long stamp = lock.readLock();
            holder = cache.get(key);
            if (holder != null) {//Return already loaded entry
                section = holder.obj;
                if (section != null) {
                    section.acquire();
                    lock.unlockRead(stamp);
                    return section;
                }
                lock.unlockRead(stamp);
            } else {//Try to create holder
                holder = new VolatileHolder<>();
                long ws = lock.tryConvertToWriteLock(stamp);
                if (ws == 0) {//Failed to convert, unlock read and get write
                    lock.unlockRead(stamp);
                    stamp = lock.writeLock();
                } else {
                    stamp = ws;
                }
                VolatileHolder<WorldSection> eHolder = cache.putIfAbsent(key, holder);
                lock.unlockWrite(stamp);
                if (eHolder == null) {//We are the loader
                    isLoader = true;
                } else {
                    holder = eHolder;
                }
            }
        }

        if (isLoader) {
            this.loadedSections.incrementAndGet();
            long stamp2 = lock.readLock();
            long stamp = this.lruLock.writeLock();
            section = this.lruSecondaryCache.remove(key);

            WorldSection removal = null;
            if (section == null && (!this.lruSecondaryCache.isEmpty()) && this.lruSize + 100 < this.lruSecondaryCache.size() + this.getLoadedCacheCount()) {
                removal = this.lruSecondaryCache.removeFirst();
            }

            this.lruLock.unlockWrite(stamp);
            if (section != null) {
                section.primeForReuse();
                section.acquire(1);
            }
            lock.unlockRead(stamp2);

            if (removal != null) {
                removal._releaseArray();
            }
        } else {
            holder.preAcquireCount.getAndAdd(1);
        }

        //If this thread was the one to create the reference then its the thread to load the section
        if (isLoader) {
            int status = 0;
            if (section == null) {//Secondary cache miss
                section = new WorldSection(WorldEngine.getLevel(key),
                        WorldEngine.getX(key),
                        WorldEngine.getY(key),
                        WorldEngine.getZ(key),
                        this);

                status = this.loader.load(section);

                if (status < 0) {
                    Logger.error("Unable to load section " + section.key + " setting to air");
                    status = 1;
                }

                if (status == 1) {
                    //We need to set the data to air as it is undefined state
                    int sky = 15;
                    int block = 0;
                    Arrays.fill(section.data, Mapper.composeMappingId((byte) (sky | (block << 4)), 0, 0));
                }
                section.acquire(1);
            }
            int preAcquireCount = holder.preAcquireCount.getAndSet(0);
            section.acquire(preAcquireCount);
            holder.postAcquireCount.set(preAcquireCount);

            //Release fence: ensure these writes happen before the volatile publish below
            VolatileHolder<WorldSection> h = holder;
            h.obj = section;
            if (nullOnEmpty && status == 1) {//If its air return null as stated, release the section aswell
                section.release();
                return null;
            }
            return section;
        } else {
            while ((section = holder.obj) == null) {
                Thread.yield();
            }

            //Try to acquire a pre lock
            if (0 < (holder.postAcquireCount.getAndAdd(-1))) {
                //We managed to acquire one of the pre locks, so just return the section
                return section;
            } else {
                if (section.tryAcquire()) {
                    return section;
                }

                //We failed everything, try get it again
                return this.acquire(key, nullOnEmpty);
            }
        }
    }

    void tryUnload(WorldSection section, int hints) {
        if (this.engine != null) this.engine.lastActiveTime = System.currentTimeMillis();
        if (section.shouldSave() && this.engine != null) {
            if (section.tryAcquire()) {
                if (section.shouldSave()) {//If we should try enqueue
                    if (!this.engine.saveSection(section, false, true)) {
                        //we didnt enqueue the section in the save queue so we must unload it manually
                        Logger.info("section raced to into save queue, we lost");
                        section.release(true, hints);//We need to try unload cause else we may loose state
                    } else {
                        //section is queued, and we gave it the acquired section, so we can just return
                        return;//We just return
                    }
                } else {
                    Logger.warn("section raced to save queue, we lost");
                    section.release(true, hints);
                }
            } else {
                if (section.shouldSave()) {
                    Logger.error("failed to acquire section, but we need to save, this is really bad");
                } else {
                    Logger.info("raced section");
                }
            }
            return;//If we reach here, we need to just return, unload pipeline will be taken care of elsewhere
        }

        if (section.getRefCount() != 0) {
            return;
        }
        int index = this.getCacheArrayIndex(section.key);
        Long2ObjectOpenHashMap<VolatileHolder<WorldSection>> cache = this.loadedSectionCache[index];
        final StampedLock lock = this.locks[index];
        long stamp = lock.writeLock();
        if (section.getRefCount() != 0) {
            lock.unlockWrite(stamp);
            return;
        }
        boolean shouldRetryExit = false;
        WorldSection sec = null;
        {
            if (this.engine != null && section.shouldSave()) {//Last call for saving
                if (section.tryAcquire()) {
                    if (!this.engine.saveSection(section, true, true)) {//not allowed to block as we are in a lock
                        shouldRetryExit |= true;//Always force retry when/if we hit this case
                        section.release(false, hints);//Special, we cannot unload here else we deadlock
                    }
                } else {
                    throw new IllegalStateException("Section was dirty but is also unloaded, this is very bad");
                }
            }

            //This is a painful case, we need to abort here if there was a funky thing that happened
            if (shouldRetryExit) {
                lock.unlockWrite(stamp);
                //retry
                this.tryUnload(section, hints);
                return;
            }

            if (section.getRefCount() == 0 && section.trySetFreed()) {
                VolatileHolder<WorldSection> cached = cache.remove(section.key);
                WorldSection obj = cached.obj;
                if (obj == null) {
                    throw new IllegalStateException("This should be impossible: " + WorldEngine.pprintPos(section.key) + " secObj: " + System.identityHashCode(section));
                }
                if (obj != section) {
                    throw new IllegalStateException("Removed section not the same as the referenced section in the cache: cached: " + obj + " got: " + section);
                }
                sec = section;
            }
        }

        WorldSection aa = null;
        if (sec != null) {
            long stamp2 = this.lruLock.writeLock();
            lock.unlockWrite(stamp);
            WorldSection a = this.lruSecondaryCache.put(section.key, section);
            if (a != null) {
                throw new IllegalStateException("duplicate sections in cache is impossible");
            }
            //If cache is bigger than its ment to be, remove the least recently used and free it
            if (this.lruSize < this.lruSecondaryCache.size()) {
                aa = this.lruSecondaryCache.removeFirst();
            }
            this.lruLock.unlockWrite(stamp2);
        } else {
            lock.unlockWrite(stamp);
        }

        if (aa != null) {
            aa._releaseArray();
        }

        if (sec != null) {
            this.loadedSections.decrementAndGet();
        }
    }

    private int getCacheArrayIndex(long pos) {
        return (int) (mixStafford13(pos) & (this.loadedSectionCache.length - 1));
    }

    public static long mixStafford13(long seed) {
        seed = (seed ^ seed >>> 30) * -4658895280553007687L;
        seed = (seed ^ seed >>> 27) * -7723592293110705685L;
        return seed ^ seed >>> 31;
    }

    public int getLoadedCacheCount() {
        return this.loadedSections.get();
    }

    public int getSecondaryCacheSize() {
        return this.lruSecondaryCache.size();
    }
}