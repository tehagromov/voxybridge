package com.gtnewhorizons.voxyangelica.common.voxelization;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

public class WorldConversionFactory {

    private static final class Cache {
        private final int[] biomeCache = new int[4 * 4 * 4];
        private final WeakHashMap<Mapper, ConcurrentHashMap<Mapper.BlockStateKey, Integer>> localMapping = new WeakHashMap<>();

        private ConcurrentHashMap<Mapper.BlockStateKey, Integer> getLocalMapping(Mapper mapper) {
            return localMapping.computeIfAbsent(mapper, k -> new ConcurrentHashMap<>());
        }
    }

    private static final ThreadLocal<Cache> THREAD_LOCAL = ThreadLocal.withInitial(Cache::new);

    //Converts a 1.7.10 chunk section snapshot into a VoxelizedSection on the executing thread.
    //All inputs are read-only snapshots taken on the chunk update thread so this is safe to run off thread.
    //biomes is the 16x16 per-column biome grid of the chunk, indexed as (z << 4) | x
    public static VoxelizedSection convert(VoxelizedSection section,
                                           Mapper stateMapper,
                                           ExtendedBlockStorage storage,
                                           BiomeGenBase[] biomes2d,
                                           ILightingSupplier lightSupplier) {
        var cache = THREAD_LOCAL.get();
        var blockCache = cache.getLocalMapping(stateMapper);

        var biomes = cache.biomeCache;
        var data = section.section;

        //The 4x4x4 biome cache shares the per-column biome of the world, each cell covers a 4x4 column footprint
        for (int y = 0; y < 4; y++) {
            for (int z = 0; z < 4; z++) {
                for (int x = 0; x < 4; x++) {
                    int biomeIdx = x + (z << 2) + (y << 4);
                    BiomeGenBase biome = biomes2d[(z << 6) + (x << 2)];
                    biomes[biomeIdx] = stateMapper.getIdForBiome(biome);
                }
            }
        }

        int nonZeroCnt = 0;
        for (int i = 0; i <= 0xFFF; i++) {
            int x = i & 0xF;
            int y = (i >> 8) & 0xF;
            int z = (i >> 4) & 0xF;

            Block block;
            int meta;
            if (storage != null) {
                block = storage.getBlockByExtId(x, y, z);
                meta = storage.getExtBlockMetadata(x, y, z);
            } else {
                block = Blocks.air;
                meta = 0;
            }

            int bId;
            if (block == Blocks.air) {
                bId = 0;
            } else {
                Mapper.BlockStateKey key = new Mapper.BlockStateKey(block, meta);
                Integer cached = blockCache.get(key);
                if (cached != null) {
                    bId = cached;
                } else {
                    bId = stateMapper.getIdForBlockState(key);
                    blockCache.put(key, bId);
                }
            }

            byte light = lightSupplier.supply(x, y, z);
            nonZeroCnt += (bId != 0) ? 1 : 0;

            int biomeIdx = Integer.compress(i, 0b1100_1100_1100);
            data[i] = Mapper.composeMappingId(light, bId, biomes[biomeIdx]);
        }

        section.lvl0NonAirCount = nonZeroCnt;
        return section;
    }

    @Deprecated
    public static void mipSection(VoxelizedSection section, Mapper mapper) {
        WorldVoxilizedSectionMipper.mipSection(section, mapper);
    }
}