package com.gtnewhorizons.voxyangelica.common.config;

import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;

public interface IMappingStorage {
    void putIdMapping(int id, ByteBuffer data);
    ConcurrentHashMap<Integer, byte[]> getIdMappingsData();
    void flush();
    void close();
}