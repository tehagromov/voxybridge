package com.gtnewhorizons.voxyangelica.common.world.service;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.thread.Service;
import com.gtnewhorizons.voxyangelica.common.thread.ServiceManager;
import com.gtnewhorizons.voxyangelica.common.voxelization.ILightingSupplier;
import com.gtnewhorizons.voxyangelica.common.voxelization.VoxelizedSection;
import com.gtnewhorizons.voxyangelica.common.voxelization.WorldConversionFactory;
import com.gtnewhorizons.voxyangelica.common.voxelization.WorldVoxilizedSectionMipper;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import com.gtnewhorizons.voxyangelica.common.world.WorldUpdater;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.util.concurrent.ConcurrentLinkedDeque;

public class VoxelIngestService {
    private static final ThreadLocal<VoxelizedSection> SECTION_CACHE = ThreadLocal.withInitial(VoxelizedSection::createEmpty);

    private final Service service;

    private static final class IngestSection {
        final int cx;
        final int cy;
        final int cz;
        final WorldEngine engine;
        //Snapshot copy (see snapshotStorage), never the live chunk storage.
        final ExtendedBlockStorage section;
        final byte[] blockLight;
        final byte[] skyLight;
        final BiomeGenBase[] biomes;

        IngestSection(int cx, int cy, int cz, WorldEngine engine, ExtendedBlockStorage section, byte[] blockLight, byte[] skyLight, BiomeGenBase[] biomes) {
            this.cx = cx;
            this.cy = cy;
            this.cz = cz;
            this.engine = engine;
            this.section = section;
            this.blockLight = blockLight;
            this.skyLight = skyLight;
            this.biomes = biomes;
        }
    }

    private final ConcurrentLinkedDeque<IngestSection> ingestQueue = new ConcurrentLinkedDeque<>();

    public VoxelIngestService(ServiceManager pool) {
        this.service = pool.createServiceNoCleanup(() -> this::processJob, 5000, "Ingest service");
    }

    private void processJob() {
        IngestSection task = this.ingestQueue.pop();
        try {
            VoxelizedSection vs = SECTION_CACHE.get().setPosition(task.cx, task.cy, task.cz);

            if (task.section == null && task.blockLight == null && task.skyLight == null) {
                //If the chunk section is empty and had no lighting, propagate an empty section
                WorldUpdater.insertUpdate(task.engine, vs.zero());
            } else {
                VoxelizedSection csec = WorldConversionFactory.convert(vs, task.engine.getMapper(), task.section, task.biomes, getLightingSupplier(task));
                WorldVoxilizedSectionMipper.mipSection(csec, task.engine.getMapper());
                WorldUpdater.insertUpdate(task.engine, csec);
            }
        } finally {
            //Release the ref we had acquired on enqueue
            task.engine.releaseRef();
        }
    }

    private static ILightingSupplier getLightingSupplier(IngestSection task) {
        byte[] sla = task.skyLight;
        byte[] bla = task.blockLight;
        boolean sl = sla != null;
        boolean bl = bla != null;
        if (sl && bl) {
            return (x, y, z) -> {
                int idx = (y << 8) | (z << 4) | x;
                int block = Math.min(15, bla[idx] & 0xFF);
                int sky = Math.min(15, sla[idx] & 0xFF);
                return (byte) (sky | (block << 4));
            };
        }
        if (bl) {
            return (x, y, z) -> {
                int idx = (y << 8) | (z << 4) | x;
                int block = Math.min(15, bla[idx] & 0xFF);
                return (byte) (block << 4);
            };
        }
        if (sl) {
            return (x, y, z) -> {
                int idx = (y << 8) | (z << 4) | x;
                int sky = Math.min(15, sla[idx] & 0xFF);
                return (byte) sky;
            };
        }
        return (x, y, z) -> (byte) 0;
    }

    //Deep-copies the block ids + metadata at enqueue time. The worker thread
    //reads the section later, while the server thread may still be
    //generating/populating the live chunk: reading the live storage off-thread
    //tears (half old air, half new stone) and bakes vertical walls/columns.
    //Lighting is snapshotted separately via copyLightNibbleArray.
    private static ExtendedBlockStorage snapshotStorage(ExtendedBlockStorage src, int cy, boolean hasSky) {
        ExtendedBlockStorage snap = new ExtendedBlockStorage(cy << 4, hasSky);
        snap.setBlockLSBArray(src.getBlockLSBArray().clone());
        NibbleArray msb = src.getBlockMSBArray();
        if (msb != null) {
            snap.setBlockMSBArray(new NibbleArray(msb.data.clone(), 4));
        }
        snap.setBlockMetadataArray(new NibbleArray(src.getMetadataArray().data.clone(), 4));
        return snap;
    }

    private static byte[] copyLightNibbleArray(NibbleArray array) {
        if (array == null) {
            return null;
        }
        byte[] out = new byte[16 * 16 * 16];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    out[(y << 8) | (z << 4) | x] = (byte) array.get(x, y, z);
                }
            }
        }
        return out;
    }

    public boolean enqueueIngest(WorldEngine engine, Chunk chunk) {
        if (!this.service.isLive()) {
            return false;
        }
        if (!engine.isLive()) {
            throw new IllegalStateException("Tried inserting chunk into WorldEngine that was not alive");
        }

        engine.markActive();

        //Biomes are per-column in 1.7.10, snapshot the whole 16x16 column grid once per chunk
        final World world = chunk.worldObj;
        final BiomeGenBase[] biomes = new BiomeGenBase[256];
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                biomes[(lz << 4) | lx] = chunk.getBiomeGenForWorldCoords(lx, lz, world.getWorldChunkManager());
            }
        }

        final boolean hasSky = !world.provider.hasNoSky;
        final ExtendedBlockStorage[] storageArrays = chunk.getBlockStorageArray();
        boolean enqueued = false;
        for (int cy = 0; cy < 16; cy++) {
            ExtendedBlockStorage storage = storageArrays[cy];
            if (storage == null) {
                continue;
            }
            enqueued = true;

            byte[] blockLight = copyLightNibbleArray(storage.getBlocklightArray());
            byte[] skyLight = hasSky ? copyLightNibbleArray(storage.getSkylightArray()) : null;

            engine.acquireRef();//Keeps the engine alive until this job processes
            this.ingestQueue.add(new IngestSection(chunk.xPosition, cy, chunk.zPosition, engine,
                snapshotStorage(storage, cy, hasSky), blockLight, skyLight, biomes));
            try {
                this.service.execute();
            } catch (Exception e) {
                Logger.error("Executing had an error: assume shutting down, aborting", e);
                engine.releaseRef();//we must manually release
                return enqueued;
            }
        }
        return enqueued;
    }

    public int getTaskCount() {
        return this.service.numJobs();
    }

    public void shutdown() {
        this.service.shutdown();
        while (!this.ingestQueue.isEmpty()) {
            //We need to manually release all our world locks
            this.ingestQueue.pop().engine.releaseRef();
        }
    }
}