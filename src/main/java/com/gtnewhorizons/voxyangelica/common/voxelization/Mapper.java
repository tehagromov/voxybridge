package com.gtnewhorizons.voxyangelica.common.voxelization;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.config.IMappingStorage;
import com.gtnewhorizons.voxyangelica.common.util.Pair;
import net.minecraft.block.Block;
import net.minecraft.block.BlockLeavesBase;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.util.ForgeDirection;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

public class Mapper {
    private static final int BLOCK_STATE_TYPE = 1;
    private static final int BIOME_TYPE = 2;

    private final IMappingStorage storage;
    public static final long UNKNOWN_MAPPING = -1;
    public static final long AIR = 0;

    private final ReentrantLock blockLock = new ReentrantLock();
    private final ConcurrentHashMap<BlockStateKey, StateEntry> block2stateEntry = new ConcurrentHashMap<>(2000, 0.75f, 10);
    private final ObjectArrayList<StateEntry> blockId2stateEntry = new ObjectArrayList<>();

    private final ReentrantLock biomeLock = new ReentrantLock();
    private final ConcurrentHashMap<String, BiomeEntry> biome2biomeEntry = new ConcurrentHashMap<>(2000, 0.75f, 10);
    private final ObjectArrayList<BiomeEntry> biomeId2biomeEntry = new ObjectArrayList<>();

    private Consumer<StateEntry> newStateCallback;
    private Consumer<BiomeEntry> newBiomeCallback;

    public Mapper(IMappingStorage storage) {
        this.storage = storage;
        var airEntry = new StateEntry(0, new BlockStateKey(Blocks.air, 0));
        this.block2stateEntry.put(airEntry.key, airEntry);
        this.blockId2stateEntry.add(airEntry);

        this.loadFromStorage();
    }

    public static boolean isAir(long id) {
        return (id & (((1L << 20) - 1) << 27)) == 0;
    }

    public static int isNotAirInt(long id) {
        return Math.min(getBlockId(id), 1);
    }

    public static int getBlockId(long id) {
        return (int) ((id >> 27) & ((1 << 20) - 1));
    }

    public static int getBiomeId(long id) {
        return (int) ((id >> 47) & 0x1FF);
    }

    public static int getLightId(long id) {
        return (int) ((id >> 56) & 0xFF);
    }

    public static long withLight(long id, int light) {
        return (id & (~(0xFFL << 56))) | (Integer.toUnsignedLong(light & 0xFF) << 56);
    }

    public static long withBlockBiome(long id, int block, int biome) {
        return (id & (0xFFL << 56)) | (Integer.toUnsignedLong(block) << 27) | (Integer.toUnsignedLong(biome) << 47);
    }

    public static long airWithLight(int light) {
        return Integer.toUnsignedLong(light & 0xFF) << 56;
    }

    public void setStateCallback(Consumer<StateEntry> stateCallback) {
        this.newStateCallback = stateCallback;
    }

    public void setBiomeCallback(Consumer<BiomeEntry> biomeCallback) {
        this.newBiomeCallback = biomeCallback;
    }

    private void loadFromStorage() {
        var mappings = this.storage.getIdMappingsData();
        List<StateEntry> sentries = new ArrayList<>();
        List<BiomeEntry> bentries = new ArrayList<>();
        List<Pair<byte[], Integer>> sentryErrors = new ArrayList<>();

        boolean[] forceResave = new boolean[1];
        for (var entry : mappings.entrySet()) {
            int entryKey = entry.getKey();
            int entryType = entryKey >>> 30;
            int id = entryKey & ((1 << 30) - 1);
            if (entryType == BLOCK_STATE_TYPE) {
                StateEntry sentry;
                try {
                    sentry = StateEntry.deserialize(id, entry.getValue(), forceResave);
                } catch (RuntimeException e) {
                    //A truncated/corrupt .dat must not brick engine creation; substitute a placeholder
                    //state that keeps the id ordering intact and force a resave to repair the file
                    System.err.println("Failed to deserialize block mapping " + entryKey + ", using placeholder: " + e);
                    e.printStackTrace();
                    sentry = new StateEntry(id, new BlockStateKey(Blocks.stone, 0));
                    forceResave[0] = true;
                }
                if (sentry.key.block == Blocks.air) {
                    System.err.println("Deserialization was air, removed block");
                    sentryErrors.add(new Pair<>(entry.getValue(), id));
                    continue;
                }
                sentries.add(sentry);
                var oldEntry = this.block2stateEntry.putIfAbsent(sentry.key, sentry);
                if (oldEntry != null) {
                    System.err.println("Multiple mappings for blockstate, using old state: " + oldEntry.id + ":" + sentry.id + ":" + sentry.key);
                }
            } else if (entryType == BIOME_TYPE) {
                BiomeEntry bentry;
                try {
                    bentry = BiomeEntry.deserialize(id, entry.getValue());
                } catch (RuntimeException e) {
                    System.err.println("Failed to deserialize biome mapping " + entryKey + ", using placeholder: " + e);
                    e.printStackTrace();
                    bentry = new BiomeEntry(id, "corrupt_" + entryKey);
                    forceResave[0] = true;
                }
                bentries.add(bentry);
                if (this.biome2biomeEntry.put(bentry.biomeName, bentry) != null) {
                    throw new IllegalStateException("Multiple mappings for biome entry");
                }
            } else {
                throw new IllegalStateException("Unknown entryType");
            }
        }

        if (!sentryErrors.isEmpty()) {
            forceResave[0] |= true;
            var rand = new Random();
            for (var error : sentryErrors) {
                while (true) {
                    int randomId = rand.nextInt(Block.blockRegistry.getKeys().size());
                    Block randomBlock = Block.getBlockById(randomId);
                    if (randomBlock != null && randomBlock != Blocks.air) {
                        var state = new StateEntry(error.right(), new BlockStateKey(randomBlock, 0));
                        if (this.block2stateEntry.put(state.key, state) == null) {
                            sentries.add(state);
                            break;
                        }
                    }
                }
            }
        }

        sentries.stream().sorted(Comparator.comparing(a -> a.id)).forEach(entry -> {
            if (this.blockId2stateEntry.size() != entry.id) {
                throw new IllegalStateException("Block entry not ordered");
            }
            this.blockId2stateEntry.add(entry);
        });

        bentries.stream().sorted(Comparator.comparing(a -> a.id)).forEach(entry -> {
            if (this.biomeId2biomeEntry.size() != entry.id) {
                throw new IllegalStateException("Biome entry not ordered. got " + entry.biomeName + " with id " + entry.id + " expected id " + this.biomeId2biomeEntry.size());
            }
            this.biomeId2biomeEntry.add(entry);
        });

        if (forceResave[0]) {
            System.err.println("Forced state resave triggered");
            this.forceResaveStates();
        } else {
            Logger.info("mapping store loaded clean (no repair needed)", sentries.size(), bentries.size());
        }
    }

    public final int getBlockStateCount() {
        return this.blockId2stateEntry.size();
    }

    private StateEntry registerNewBlockState(BlockStateKey key) {
        this.blockLock.lock();
        var entry = this.block2stateEntry.get(key);
        if (entry != null) {
            this.blockLock.unlock();
            return entry;
        }

        entry = new StateEntry(this.blockId2stateEntry.size(), key);
        this.blockId2stateEntry.add(entry);
        this.block2stateEntry.put(key, entry);
        this.blockLock.unlock();

        byte[] serialized = entry.serialize();
        ByteBuffer buffer = ByteBuffer.allocateDirect(serialized.length);
        buffer.put(serialized);
        buffer.rewind();
        this.storage.putIdMapping(entry.id | (BLOCK_STATE_TYPE << 30), buffer);

        if (this.newStateCallback != null) this.newStateCallback.accept(entry);
        return entry;
    }

    private BiomeEntry registerNewBiome(String biomeName) {
        this.biomeLock.lock();
        var entry = this.biome2biomeEntry.get(biomeName);
        if (entry != null) {
            this.biomeLock.unlock();
            return entry;
        }
        entry = new BiomeEntry(this.biomeId2biomeEntry.size(), biomeName);
        this.biomeId2biomeEntry.add(entry);
        this.biome2biomeEntry.put(biomeName, entry);
        this.biomeLock.unlock();

        byte[] serialized = entry.serialize();
        ByteBuffer buffer = ByteBuffer.allocateDirect(serialized.length);
        buffer.put(serialized);
        buffer.rewind();
        this.storage.putIdMapping(entry.id | (BIOME_TYPE << 30), buffer);

        if (this.newBiomeCallback != null) this.newBiomeCallback.accept(entry);
        return entry;
    }

    public long getBaseId(byte light, BlockStateKey key, BiomeGenBase biome) {
        if (key.block == Blocks.air) return Byte.toUnsignedLong(light) << 56;
        return composeMappingId(light, this.getIdForBlockState(key), this.getIdForBiome(biome));
    }

    public BlockStateKey getBlockStateFromBlockId(int blockId) {
        return this.blockId2stateEntry.get(blockId).key;
    }

    public int getIdForBlockState(BlockStateKey key) {
        if (key.block == Blocks.air) {
            return 0;
        }
        var mapping = this.block2stateEntry.get(key);
        if (mapping == null) {
            mapping = this.registerNewBlockState(key);
        }
        return mapping.id;
    }

    public int getBlockStateOpacity(long mappingId) {
        return this.getBlockStateOpacity(getBlockId(mappingId));
    }

    public int getBlockStateOpacity(int blockId) {
        return this.blockId2stateEntry.get(blockId).opacity;
    }

    public int getIdForBiome(BiomeGenBase biome) {
        if (biome == null) return 0;
        String biomeName = biome.biomeName;
        var entry = this.biome2biomeEntry.get(biomeName);
        if (entry == null) {
            entry = this.registerNewBiome(biomeName);
        }
        return entry.id;
    }

    public static long composeMappingId(byte light, int blockId, int biomeId) {
        if (blockId == AIR) {
            return Byte.toUnsignedLong(light) << 56;
        }
        return (Byte.toUnsignedLong(light) << 56) | (Integer.toUnsignedLong(biomeId) << 47) | (Integer.toUnsignedLong(blockId) << 27);
    }

    public StateEntry[] getStateEntries() {
        this.blockLock.lock();
        var set = new ArrayList<>(this.blockId2stateEntry);
        StateEntry[] out = new StateEntry[set.size()];
        int i = 0;
        for (var entry : set) {
            if (entry.id != i++) {
                throw new IllegalStateException();
            }
            out[i - 1] = entry;
        }
        this.blockLock.unlock();
        return out;
    }

    public BiomeEntry[] getBiomeEntries() {
        this.biomeLock.lock();
        var set = new ArrayList<>(this.biomeId2biomeEntry);
        BiomeEntry[] out = new BiomeEntry[set.size()];
        int i = 0;
        for (var entry : set) {
            if (entry.id != i++) {
                throw new IllegalStateException();
            }
            out[i - 1] = entry;
        }
        this.biomeLock.unlock();
        return out;
    }

    public void forceResaveStates() {
        var blocks = new ArrayList<>(this.block2stateEntry.values());
        var biomes = new ArrayList<>(this.biome2biomeEntry.values());

        for (var entry : blocks) {
            if (entry.key.block == Blocks.air && entry.id == 0) {
                continue;
            }
            if (this.blockId2stateEntry.indexOf(entry) != entry.id) {
                throw new IllegalStateException("State Id NOT THE SAME: arr:" + this.blockId2stateEntry.indexOf(entry) + " entry: " + entry.id);
            }
            byte[] serialized = entry.serialize();
            ByteBuffer buffer = ByteBuffer.allocateDirect(serialized.length);
            buffer.put(serialized);
            buffer.rewind();
            this.storage.putIdMapping(entry.id | (BLOCK_STATE_TYPE << 30), buffer);
        }

        for (var entry : biomes) {
            if (this.biomeId2biomeEntry.indexOf(entry) != entry.id) {
                throw new IllegalStateException("Biome Id NOT THE SAME");
            }

            byte[] serialized = entry.serialize();
            ByteBuffer buffer = ByteBuffer.allocateDirect(serialized.length);
            buffer.put(serialized);
            buffer.rewind();
            this.storage.putIdMapping(entry.id | (BIOME_TYPE << 30), buffer);
        }

        this.storage.flush();
    }

    public void close() {
    }

    public static final class BlockStateKey {
        public final Block block;
        public final int meta;

        public BlockStateKey(Block block, int meta) {
            this.block = block;
            this.meta = meta;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (o == null || getClass() != o.getClass()) return false;
            BlockStateKey that = (BlockStateKey) o;
            return meta == that.meta && block == that.block;
        }

        @Override
        public int hashCode() {
            int result = block != null ? block.hashCode() : 0;
            result = 31 * result + meta;
            return result;
        }

        @Override
        public String toString() {
            return block.getUnlocalizedName() + ":" + meta;
        }
    }

    public static final class StateEntry {
        public final int id;
        public final BlockStateKey key;
        public final int opacity;

        public StateEntry(int id, BlockStateKey key) {
            this.id = id;
            this.key = key;
            if (key.block instanceof BlockLeavesBase) {
                this.opacity = 15;
            } else {
                this.opacity = key.block.getLightOpacity();
            }
        }

        public byte[] serialize() {
            try {
                NBTTagCompound compound = new NBTTagCompound();
                compound.setInteger("id", this.id);
                compound.setString("block", Block.blockRegistry.getNameForObject(this.key.block));
                compound.setInteger("meta", this.key.meta);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                DataOutputStream dos = new DataOutputStream(new GZIPOutputStream(baos));
                CompressedStreamTools.write(compound, dos);
                dos.close();
                return baos.toByteArray();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        public static StateEntry deserialize(int id, byte[] data, boolean[] forceResave) {
            try {
                ByteArrayInputStream bais = new ByteArrayInputStream(data);
                DataInputStream dis = new DataInputStream(new GZIPInputStream(bais));
                NBTTagCompound compound = CompressedStreamTools.read(dis);
                dis.close();

                if (compound.getInteger("id") != id) {
                    throw new IllegalStateException("Encoded id != expected id");
                }

                String blockName = compound.getString("block");
                int meta = compound.getInteger("meta");
                Block block = Block.getBlockFromName(blockName);

                if (block == null) {
                    System.err.println("Could not decode block: " + blockName + ", setting to air");
                    return new StateEntry(id, new BlockStateKey(Blocks.air, 0));
                }

                return new StateEntry(id, new BlockStateKey(block, meta));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }

    public static final class BiomeEntry {
        public final int id;
        public final String biomeName;

        public BiomeEntry(int id, String biomeName) {
            this.id = id;
            this.biomeName = biomeName;
        }

        public byte[] serialize() {
            try {
                NBTTagCompound compound = new NBTTagCompound();
                compound.setInteger("id", this.id);
                compound.setString("biome_id", this.biomeName);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                DataOutputStream dos = new DataOutputStream(new GZIPOutputStream(baos));
                CompressedStreamTools.write(compound, dos);
                dos.close();
                return baos.toByteArray();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        public static BiomeEntry deserialize(int id, byte[] data) {
            try {
                ByteArrayInputStream bais = new ByteArrayInputStream(data);
                DataInputStream dis = new DataInputStream(new GZIPInputStream(bais));
                NBTTagCompound compound = CompressedStreamTools.read(dis);
                dis.close();

                if (compound.getInteger("id") != id) {
                    throw new IllegalStateException("Encoded id != expected id");
                }
                String biome = compound.getString("biome_id");
                return new BiomeEntry(id, biome);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
    }
}