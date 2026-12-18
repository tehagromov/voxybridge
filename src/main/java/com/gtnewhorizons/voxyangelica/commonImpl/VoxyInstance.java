package com.gtnewhorizons.voxyangelica.commonImpl;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.config.section.SectionStorage;
import com.gtnewhorizons.voxyangelica.common.thread.ServiceManager;
import com.gtnewhorizons.voxyangelica.common.thread.UnifiedServiceThreadPool;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import com.gtnewhorizons.voxyangelica.common.world.service.SectionSavingService;
import com.gtnewhorizons.voxyangelica.common.world.service.VoxelIngestService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.locks.StampedLock;
import java.util.function.BooleanSupplier;

//TODO: add thread access verification (I.E. only accessible on a single thread)
public abstract class VoxyInstance {
    private volatile boolean isRunning = true;
    private final Thread worldCleaner;
    public final BooleanSupplier savingServiceRateLimiter;//Can run if this returns true
    protected final UnifiedServiceThreadPool threadPool;
    protected final SectionSavingService savingService;
    protected final VoxelIngestService ingestService;

    private final StampedLock activeWorldLock = new StampedLock();
    private final HashMap<WorldIdentifier, WorldEngine> activeWorlds = new HashMap<>();

    public VoxyInstance() {
        Logger.info("Initializing voxy instance");
        this.threadPool = new UnifiedServiceThreadPool();
        this.threadPool.setNumThreads(3);
        this.savingService = new SectionSavingService(this.getServiceManager());
        this.ingestService = new VoxelIngestService(this.getServiceManager());
        this.savingServiceRateLimiter = () -> this.savingService.getTaskCount() < 1200;
        this.worldCleaner = new Thread(() -> {
            try {
                while (this.isRunning) {
                    //noinspection BusyWait
                    Thread.sleep(1000);
                    this.cleanIdle();
                }
            } catch (InterruptedException e) {
                //We are exiting, so just exit
            } catch (Exception e) {
                Logger.error("Exception in world cleaner", e);
            }
        });
        this.worldCleaner.setPriority(Thread.MIN_PRIORITY);
        this.worldCleaner.setName("Active world cleaner");
        this.worldCleaner.setDaemon(true);
        this.worldCleaner.start();
    }

    public ServiceManager getServiceManager() {
        return this.threadPool.serviceManager;
    }

    public UnifiedServiceThreadPool getThreadPool() {
        return this.threadPool;
    }

    public VoxelIngestService getIngestService() {
        return this.ingestService;
    }

    public boolean isRunning() {
        return this.isRunning;
    }

    public WorldEngine getNullable(WorldIdentifier identifier) {
        if (!this.isRunning) {
            return null;
        }
        WorldEngine world = identifier.getCachedEngine();
        if (world != null) {
            if (world.isLive()) {
                return world;
            }
            identifier.clearCachedEngine();
            world = null;
        }
        if (world == null) {
            long stamp = this.activeWorldLock.readLock();
            world = this.activeWorlds.get(identifier);
            this.activeWorldLock.unlockRead(stamp);
            if (world != null) {
                identifier.setCachedEngine(world);
            }
        }
        if (world != null) {
            world.markActive();
        }
        return world;
    }

    public WorldEngine getOrCreate(WorldIdentifier identifier) {
        return this.getOrCreate(identifier, false);
    }

    public WorldEngine getOrCreate(WorldIdentifier identifier, boolean incrementRef) {
        if (!this.isRunning) {
            Logger.error("Tried getting world object on voxy instance but its not running");
            return null;
        }
        WorldEngine world = this.getNullable(identifier);
        if (world != null) {
            world.markActive();
            if (incrementRef) {
                world.acquireRef();
            }
            return world;
        }

        long stamp = this.activeWorldLock.writeLock();

        if (!this.isRunning) {
            Logger.error("Tried getting world object on voxy instance but its not running");
            this.activeWorldLock.unlockWrite(stamp);
            return null;
        }

        world = this.activeWorlds.get(identifier);
        if (world == null) {
            world = this.createWorld(identifier);
        }
        world.markActive();

        if (incrementRef) {
            world.acquireRef();
        }

        this.activeWorldLock.unlockWrite(stamp);
        identifier.setCachedEngine(world);
        return world;
    }

    protected abstract SectionStorage createStorage(WorldIdentifier identifier);

    private WorldEngine createWorld(WorldIdentifier identifier) {
        if (!this.isRunning) {
            throw new IllegalStateException("Cannot create world while not running");
        }
        if (this.activeWorlds.containsKey(identifier)) {
            throw new IllegalStateException("Existing world with identifier");
        }
        Logger.info("Creating new world engine: " + identifier.getLongHash() + "@" + System.identityHashCode(this));
        WorldEngine world = new WorldEngine(this.createStorage(identifier));
        world.setSaveCallback(this.savingService::enqueueSave);
        this.activeWorlds.put(identifier, world);
        return world;
    }

    public void cleanIdle() {
        List<WorldIdentifier> idleWorlds = null;
        {
            long stamp = this.activeWorldLock.readLock();
            for (var pair : this.activeWorlds.entrySet()) {
                if (pair.getValue().isWorldIdle()) {
                    if (idleWorlds == null) {
                        idleWorlds = new ArrayList<>();
                    }
                    idleWorlds.add(pair.getKey());
                }
            }
            this.activeWorldLock.unlockRead(stamp);
        }

        if (idleWorlds != null) {
            long stamp = this.activeWorldLock.writeLock();
            for (WorldIdentifier id : idleWorlds) {
                WorldEngine world = this.activeWorlds.remove(id);
                if (world == null) {
                    continue;//Race condition between unlock read and acquire write
                }
                if (!world.isWorldIdle()) {
                    this.activeWorlds.put(id, world);
                    continue;//No longer idle
                }
                Logger.info("Shutting down idle world: " + id.getLongHash());
                id.clearCachedEngine();
                //If is here close and free the world
                world.free();
            }
            this.activeWorldLock.unlockWrite(stamp);
        }
    }

    public void addDebug(List<String> debug) {
        debug.add("I/S/AWSC: " + this.ingestService.getTaskCount() + "/" + this.savingService.getTaskCount() + "/[" +
            this.activeWorlds.values().stream().map(a -> "" + a.getActiveSectionCount()).collect(java.util.stream.Collectors.joining(", ")) + "]");
    }

    public boolean isIngestEnabled(WorldIdentifier worldId) {
        return true;
    }

    public void shutdown() {
        Logger.info("Shutting down voxy instance");
        this.isRunning = false;
        try {
            this.worldCleaner.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        this.cleanIdle();

        try {
            this.ingestService.shutdown();
        } catch (Exception e) {
            Logger.error(e);
        }
        try {
            this.savingService.shutdown();
        } catch (Exception e) {
            Logger.error(e);
        }

        long stamp = this.activeWorldLock.writeLock();

        if (!this.activeWorlds.isEmpty()) {
            for (WorldEngine world : new ArrayList<>(this.activeWorlds.values())) {
                if (world.isWorldUsed()) {
                    this.activeWorldLock.unlockWrite(stamp);
                    Logger.error("Not all worlds shutdown, force closing world that is in use");
                    long deadline = System.currentTimeMillis() + 5000;
                    while (world.isWorldUsed() && System.currentTimeMillis() < deadline) {
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }
                    stamp = this.activeWorldLock.writeLock();
                }
                //Free the world
                world.free();
            }
            this.activeWorlds.clear();
        }

        try {
            this.threadPool.shutdown();
        } catch (Exception e) {
            Logger.error(e);
        }

        if (!this.activeWorlds.isEmpty()) {
            throw new IllegalStateException("Not all worlds shutdown");
        }
        Logger.info("Instance shutdown");
        this.activeWorldLock.unlockWrite(stamp);
    }
}