package com.gtnewhorizons.voxyangelica.common.world;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.ThreadLocalMemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;
import com.gtnewhorizons.voxyangelica.common.voxelization.Mapper;
import it.unimi.dsi.fastutil.longs.Long2ShortOpenHashMap;

public class SaveLoadSystem3 {
    public static final int STORAGE_VERSION = 0;

    private static final class SerializationCache {
        final Long2ShortOpenHashMap lutMapCache;
        final MemoryBuffer memoryBuffer;

        SerializationCache() {
            this.lutMapCache = new Long2ShortOpenHashMap(1024);
            this.lutMapCache.defaultReturnValue((short) -1);
            this.memoryBuffer = ThreadLocalMemoryBuffer.create(WorldSection.SECTION_VOLUME * 2 + WorldSection.SECTION_VOLUME * 8 + 1024);
        }
    }

    //Morton decode/encode (y,z,x ordering), manual implementation for Java 8 compat
    public static int lin2z(int i) {
        int x = i & 0x1F;
        int y = (i >> 10) & 0x1F;
        int z = (i >> 5) & 0x1F;
        return depositBits(x, 0b1001001001001) | depositBits(y, 0b10010010010010) | depositBits(z, 0b100100100100100);
    }

    public static int z2lin(int i) {
        int x = extractBits(i, 0b1001001001001);
        int y = extractBits(i, 0b10010010010010);
        int z = extractBits(i, 0b100100100100100);
        return x | (y << 10) | (z << 5);
    }

    private static int depositBits(int value, int mask) {
        int res = 0;
        int bit = 0;
        for (int k = 0; k < 32; k++) {
            if (((mask >> k) & 1) != 0) {
                res |= (((value >>> bit) & 1) << k);
                bit++;
            }
        }
        return res;
    }

    private static int extractBits(int value, int mask) {
        int res = 0;
        int bit = 0;
        for (int k = 0; k < 32; k++) {
            if (((mask >> k) & 1) != 0) {
                res |= (((value >>> k) & 1) << bit);
                bit++;
            }
        }
        return res;
    }

    private static final ThreadLocal<SerializationCache> CACHE = ThreadLocal.withInitial(SerializationCache::new);

    public static MemoryBuffer serialize(WorldSection section) {
        SerializationCache cache = CACHE.get();
        long[] data = section.data;

        Long2ShortOpenHashMap LUT = cache.lutMapCache;
        LUT.clear();

        MemoryBuffer buffer = cache.memoryBuffer.createUntrackedUnfreeableReference();
        long ptr = buffer.address;

        UnsafeUtil.memPutLong(ptr, section.key);
        ptr += 8;
        long metadataPtr = ptr;
        ptr += 8;

        long blockPtr = ptr;
        ptr += WorldSection.SECTION_VOLUME * 2;
        long prev = data[0];
        UnsafeUtil.memPutLong(ptr, prev);
        ptr += 8;
        LUT.put(prev, (short) 0);
        short mapping = 0;
        for (long v : data) {
            if (prev != v) {
                prev = v;
                mapping = LUT.putIfAbsent(v, (short) LUT.size());
                if (mapping == -1) {
                    mapping = (short) (LUT.size() - 1);
                    UnsafeUtil.memPutLong(ptr, v);
                    ptr += 8;
                }
            }
            UnsafeUtil.memPutShort(blockPtr, mapping);
            blockPtr += 2;
        }
        if (LUT.size() >= 1 << 16) {
            throw new IllegalStateException();
        }

        long metadata = 0;
        metadata |= Integer.toUnsignedLong(LUT.size());
        metadata |= Byte.toUnsignedLong(section.getNonEmptyChildren()) << 16;

        UnsafeUtil.memPutLong(metadataPtr, metadata);

        return buffer.subSize(ptr - buffer.address);//Does not get freed
    }

    public static boolean deserialize(WorldSection section, MemoryBuffer data) {
        long ptr = data.address;
        long key = UnsafeUtil.memGetLong(ptr);
        ptr += 8;

        if (section.key != key) {
            Logger.error("Decompressed section not the same as requested. got: " + key + " expected: " + section.key);
            return false;
        }

        final long metadata = UnsafeUtil.memGetLong(ptr);
        ptr += 8;
        section._unsafeSetNonEmptyChildren((byte) ((metadata >>> 16) & 0xFF));
        final long lutBasePtr = ptr + WorldSection.SECTION_VOLUME * 2;

        final long[] blockData = section.data;
        for (int i = 0; i < WorldSection.SECTION_VOLUME; i++) {
            blockData[i] = UnsafeUtil.memGetLong(lutBasePtr + Short.toUnsignedLong(UnsafeUtil.memGetShort(ptr)) * 8L);
            ptr += 2;
        }

        if (section.lvl == 0) {
            int notEmpty = 0;
            for (long block : blockData) {
                notEmpty += Mapper.isNotAirInt(block);
            }
            section.addNonEmptyBlockCount(notEmpty - section.getNonEmptyBlockCount());
        }
        return true;
    }
}