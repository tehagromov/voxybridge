package com.gtnewhorizons.voxyangelica.client.core.model;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.voxelization.Mapper;

import net.minecraft.world.biome.BiomeGenBase;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

//Per-biome tint table for the LoD shaders.
//
//1.7.10 does not bake biome colour into chunk geometry: every grass/leaf/vine/
//water face is drawn with a gray texture and multiplied at draw time by
//Block#colorMultiplier, which asks the biome:
//  grass/ tall grass / double plant -> BiomeGenBase#getBiomeGrassColor
//  leaves / vine                    -> BiomeGenBase#getBiomeFoliageColor
//  water                            -> BiomeGenBase#getWaterColorMultiplier
//The LoD never ran that lookup, so every biome shared one hard-coded colour
//(plains green) and a taiga next to a swamp looked identical.
//
//The shader side already knows how to do it: quad_util.glsl maps
//  modelHasBiomeLUT -> tint = colourData[model.colourTint + quadBiomeId]
//so all this class has to provide is the colourData array. Layout: three
//tables of BIOME_STRIDE entries (one per table kind), which is why
//ClientModelBakery stores table base + biome id as the model's colourTint.
//Entries that have no biome (or a biome that throws) stay white = untinted.
public final class BiomeColours {
    //9 bits in the packed quad (extractBiomeId), so every table starts on a
    //multiple of 512 and no two tables can ever overlap.
    public static final int BIOME_STRIDE = 512;

    public static final int TABLE_GRASS = 0;
    public static final int TABLE_FOLIAGE = 1;
    public static final int TABLE_WATER = 2;

    public static final int GRASS_BASE = TABLE_GRASS * BIOME_STRIDE;
    public static final int FOLIAGE_BASE = TABLE_FOLIAGE * BIOME_STRIDE;
    public static final int WATER_BASE = TABLE_WATER * BIOME_STRIDE;

    public static final int COUNT = 3 * BIOME_STRIDE;

    //Neutral y for the per-biome colour calls; the coords only feed Forge's
    //BiomeEvent hooks, a per-biome table cannot honour per-position overrides.
    private static final int PROBE_Y = 64;

    private BiomeColours() {}

    //True when a colourTint value is a table base rather than a literal RGB.
    public static boolean isBiomeTableTint(int tint) {
        return tint == GRASS_BASE || tint == FOLIAGE_BASE || tint == WATER_BASE;
    }

    //The index the shader uses is NOT BiomeGenBase#biomeID: the mapper numbers
    //biomes by name in the order it first meets them (Mapper.BiomeEntry.id), and
    //that number is what ends up in the packed quad. So the table has to be
    //built from the mapper's own biome list, in its own order.
    public static int[] build(Mapper mapper) {
        final int[] lut = new int[COUNT];
        Arrays.fill(lut, 0xFFFFFF);
        if (mapper == null) {
            return lut;
        }

        final Map<String, BiomeGenBase> byName = new HashMap<>();
        try {
            BiomeGenBase[] biomes = BiomeGenBase.getBiomeGenArray();
            if (biomes != null) {
                for (BiomeGenBase biome : biomes) {
                    if (biome != null && biome.biomeName != null) {
                        byName.put(biome.biomeName, biome);
                    }
                }
            }
        } catch (Throwable t) {
            Logger.warn("BiomeColours: biome list unavailable, LoD stays untinted: " + t);
            return lut;
        }

        Mapper.BiomeEntry[] entries;
        try {
            entries = mapper.getBiomeEntries();
        } catch (Throwable t) {
            Logger.warn("BiomeColours: mapper biome list unavailable: " + t);
            return lut;
        }

        int filled = 0;
        final int n = Math.min(entries.length, BIOME_STRIDE);
        for (int id = 0; id < n; id++) {
            final Mapper.BiomeEntry entry = entries[id];
            if (entry == null) {
                continue;
            }
            final BiomeGenBase biome = byName.get(entry.biomeName);
            if (biome == null) {
                continue;
            }
            lut[GRASS_BASE + id] = grass(biome);
            lut[FOLIAGE_BASE + id] = foliage(biome);
            lut[WATER_BASE + id] = water(biome);
            filled++;
        }
        Logger.info("BiomeColours: LUT built for " + filled + "/" + n + " mapped biomes (grass/foliage/water)");
        return lut;
    }

    private static int grass(BiomeGenBase biome) {
        try {
            return biome.getBiomeGrassColor(0, PROBE_Y, 0) & 0xFFFFFF;
        } catch (Throwable t) {
            return 0x91BD59;
        }
    }

    private static int foliage(BiomeGenBase biome) {
        try {
            return biome.getBiomeFoliageColor(0, PROBE_Y, 0) & 0xFFFFFF;
        } catch (Throwable t) {
            return 0x48B518;
        }
    }

    private static int water(BiomeGenBase biome) {
        try {
            return biome.getWaterColorMultiplier() & 0xFFFFFF;
        } catch (Throwable t) {
            return 0xFFFFFF;
        }
    }
}
