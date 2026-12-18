package com.gtnewhorizons.voxyangelica.commonImpl;

import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;

public class WorldIdentifier {
    public final int dimensionId;
    public final long biomeSeed;
    public final String worldName;
    private final long hashCode;
    private transient WorldEngine cachedEngineObject;

    public WorldIdentifier(int dimensionId, long biomeSeed, String worldName) {
        this.dimensionId = dimensionId;
        this.biomeSeed = biomeSeed;
        this.worldName = worldName;
        this.hashCode = mixStafford13(dimensionId) ^ mixStafford13(biomeSeed) ^ mixStafford13(worldName.hashCode());
    }

    public static WorldIdentifier of(World world) {
        if (world == null) {
            return null;
        }
        String name = "";
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc != null) {
            final IntegratedServer server = mc.getIntegratedServer();
            if (server != null) {
                name = server.getFolderName();
                //In 1.7.10 the client and server World objects in an integrated server can disagree
                //on getSeed(), which would split the voxel data into two engines (one fed by the
                //client path, the other by the pregenerator) that never share sections. Use the
                //server's world for this dimension as the canonical source so every caller of
                //WorldIdentifier.of() (client ingest, pregenerator, renderer) resolves to one engine.
                WorldServer serverWorld = server.worldServerForDimension(world.provider.dimensionId);
                if (serverWorld != null) {
                    world = serverWorld;
                }
            } else if (mc.func_147104_D() != null) {
                name = mc.func_147104_D().serverIP;
            }
        }
        return new WorldIdentifier(world.provider.dimensionId, world.getSeed(), name);
    }

    public long getLongHash() {
        return this.hashCode;
    }

    public static long mixStafford13(long seed) {
        seed += 918759875987111L;
        seed = (seed ^ seed >>> 30) * -4658895280553007687L;
        seed = (seed ^ seed >>> 27) * -7723592293110705685L;
        return seed ^ seed >>> 31;
    }

    WorldEngine getCachedEngine() {
        return this.cachedEngineObject;
    }

    void setCachedEngine(WorldEngine engine) {
        this.cachedEngineObject = engine;
    }

    void clearCachedEngine() {
        this.cachedEngineObject = null;
    }

    @Override
    public int hashCode() {
        return (int) this.hashCode;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof WorldIdentifier)) {
            return false;
        }
        WorldIdentifier other = (WorldIdentifier) obj;
        return other.hashCode == this.hashCode && other.dimensionId == this.dimensionId && other.biomeSeed == this.biomeSeed && other.worldName.equals(this.worldName);
    }

    @Override
    public String toString() {
        return "WorldIdentifier[" + this.dimensionId + ", " + this.biomeSeed + ", " + this.worldName + "]";
    }
}