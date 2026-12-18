package com.gtnewhorizons.voxyangelica.common.config.section;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.config.IMappingStorage;
import com.gtnewhorizons.voxyangelica.common.config.storage.FileMappingStorage;
import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;
import com.gtnewhorizons.voxyangelica.common.world.SaveLoadSystem3;
import com.gtnewhorizons.voxyangelica.common.world.WorldSection;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongConsumer;

public class FileSectionStorage extends SectionStorage {
    public static final int BIGGEST_SERIALIZED_SECTION_SIZE = 32 * 32 * 32 * 8 * 2 + 8;

    private final File dataDir;
    private final File sectionDir;
    private final FileMappingStorage mappingStorage;

    public FileSectionStorage(File dataDir) {
        this.dataDir = dataDir;
        this.sectionDir = new File(dataDir, "sections");
        if (!sectionDir.exists()) {
            sectionDir.mkdirs();
        }
        this.mappingStorage = new FileMappingStorage(new File(dataDir, "mappings"));
    }

    private static File sectionFile(File sectionDir, int level, long key) {
        File dir = new File(sectionDir, Integer.toString(level));
        return new File(dir, Long.toHexString(key) + ".vxs");
    }

    @Override
    public int loadSection(WorldSection into) {
        File file = sectionFile(sectionDir, into.lvl, into.key);
        if (!file.exists()) {
            return 1;
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file.toPath());
        } catch (IOException e) {
            Logger.error("Failed to read section file " + file, e);
            return 1;
        }
        MemoryBuffer buffer = new MemoryBuffer(bytes.length);
        UnsafeUtil.memcpy(bytes, bytes.length, buffer.address);
        boolean ok = SaveLoadSystem3.deserialize(into, buffer);
        buffer.free();
        if (!ok) {
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException ignored) {
            }
            Arrays.fill(into._unsafeGetRawDataArray(), com.gtnewhorizons.voxyangelica.common.voxelization.Mapper.AIR);
            Logger.error("Section " + into.lvl + ", " + into.x + ", " + into.y + ", " + into.z + " was unable to load, removing");
            return -1;
        }
        return 0;
    }

    @Override
    public void saveSection(WorldSection section) {
        MemoryBuffer saveData = SaveLoadSystem3.serialize(section);
        byte[] bytes = UnsafeUtil.readBytes(saveData.address, (int) saveData.size);
        File file = sectionFile(sectionDir, section.lvl, section.key);
        File parent = file.getParentFile();
        if (!parent.exists()) {
            parent.mkdirs();
        }
        try {
            Files.write(file.toPath(), bytes);
        } catch (IOException e) {
            Logger.error("Failed to write section file " + file, e);
        }
    }

    @Override
    public void putIdMapping(int id, ByteBuffer data) {
        this.mappingStorage.putIdMapping(id, data);
    }

    @Override
    public ConcurrentHashMap<Integer, byte[]> getIdMappingsData() {
        return this.mappingStorage.getIdMappingsData();
    }

    @Override
    public void flush() {
        this.mappingStorage.flush();
    }

    @Override
    public void close() {
        this.mappingStorage.close();
    }

    @Override
    public void iteratePositions(int level, LongConsumer consumer) {
        File dir = new File(sectionDir, Integer.toString(level));
        File[] files = dir.listFiles((d, name) -> name.endsWith(".vxs"));
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                try {
                    long key = Long.parseLong(name.substring(0, name.length() - 4), 16);
                    consumer.accept(key);
                } catch (NumberFormatException e) {
                    Logger.error("Invalid section filename: " + name);
                }
            }
        }
    }

    public int getStoredSectionCount(int level) {
        File dir = new File(sectionDir, Integer.toString(level));
        File[] files = dir.listFiles((d, name) -> name.endsWith(".vxs"));
        return files == null ? 0 : files.length;
    }
}