package com.gtnewhorizons.voxyangelica.common.config.storage;

import com.gtnewhorizons.voxyangelica.common.config.IMappingStorage;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class FileMappingStorage implements IMappingStorage {
    //A mapping id can be written concurrently from different engines/threads (ingest worker
    //registering new states while another engine force-resaves on shutdown). Serialize the
    //process-wide write and use a unique tmp name so the tmp+rename can never be torn.
    private static final Object WRITE_LOCK = new Object();
    private static final AtomicLong WRITE_SEQ = new AtomicLong();

    private final File dataDir;
    //ConcurrentHashMap on purpose: many ingest workers register new states at once, and biome ids
    //encode to negative ints that break fastutil's open-addressing sentinel handling.
    private final ConcurrentHashMap<Integer, byte[]> cache = new ConcurrentHashMap<>();

    public FileMappingStorage(File dataDir) {
        this.dataDir = dataDir;
        if (!dataDir.exists()) {
            dataDir.mkdirs();
        }
        loadCache();
    }

    private void loadCache() {
        File[] files = dataDir.listFiles((dir, name) -> name.endsWith(".dat"));
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                String idStr = name.substring(0, name.length() - 4);
                try {
                    int id = Integer.parseInt(idStr);
                    byte[] data = Files.readAllBytes(file.toPath());
                    cache.put(id, data);
                } catch (NumberFormatException | IOException e) {
                    System.err.println("Failed to load mapping file: " + file.getName() + " - " + e.getMessage());
                }
            }
        }
    }

    @Override
    public void putIdMapping(int id, ByteBuffer data) {
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        cache.put(id, bytes);

        //Value is already serialized by the caller (Mapper.serialize gzips the NBT once). Store
        //it verbatim: atomically (unique tmp file + rename) and process-wide, so a crash/kill or a
        //concurrent writer can never leave a truncated .dat that breaks an engine recreation
        synchronized (WRITE_LOCK) {
            File file = new File(dataDir, id + ".dat");
            File tmp = new File(dataDir, id + ".dat.tmp" + WRITE_SEQ.incrementAndGet());
            try {
                Files.write(tmp.toPath(), bytes);
            } catch (IOException e) {
                System.err.println("Failed to save mapping " + id + ": " + e.getMessage());
                return;
            }
            try {
                try {
                    Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                System.err.println("Failed to finalize mapping " + id + ": " + e.getMessage());
            } finally {
                try {
                    Files.deleteIfExists(tmp.toPath());
                } catch (IOException ignored) {
                }
            }
        }
    }

    @Override
    public ConcurrentHashMap<Integer, byte[]> getIdMappingsData() {
        return cache;
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }
}