package com.voxybridge;

import com.voxybridge.common.Logger;
import com.voxybridge.commonImpl.ChunkPregenerator;
import com.voxybridge.commonImpl.VoxyAngelicaInstance;
import com.voxybridge.commonImpl.WorldIdentifier;
import com.voxybridge.common.world.WorldEngine;
import com.voxybridge.client.config.VoxyConfig;
import com.voxybridge.client.core.VoxyRenderSystem;
import com.voxybridge.client.core.rendering.bounding.IBoundStore;
import com.voxybridge.client.render.VoxyWorldFrameBufferBridge;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.Mod.EventHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.event.FMLServerStoppingEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.terraingen.PopulateChunkEvent;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.WorldEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

@Mod(modid = VoxyAngelica.MODID, name = VoxyAngelica.NAME, version = Tags.VERSION, dependencies = "after:angelica@[2.1,);after:gtnhlib@[0.11,)")
public class VoxyAngelica {
    public static final String MODID = "voxybridge";
    public static final String NAME = "Voxy Angelica";

    //In 1.7.10 the client fires ChunkEvent.Load on the client chunk before its data has been
    //written by the packet handler, so we defer ingestion by one client tick
    private final Map<World, Set<Integer>> pendingChunks = new HashMap<>();

    private final ChunkPregenerator pregenerator = new ChunkPregenerator();

    private int statsTickCounter;

    @EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        if (com.voxybridge.bridge.AngelicaBridge.isPresent()) {
            Logger.info("Voxy Bridge: Angelica GLStateManager found, routing GL state through it");
        } else {
            Logger.warn("Voxy Bridge: Angelica not found, using raw GL calls");
        }
    }

    @EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(this);
        FMLCommonHandler.instance().bus().register(this);
    }

    @EventHandler
    public void postInit(FMLPostInitializationEvent event) {
    }

    @EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new VoxyModelsCommand());
    }

    @EventHandler
    public void serverStopping(FMLServerStoppingEvent event) {
        this.pendingChunks.clear();
        shutdownRenderSystem();
        VoxyAngelicaInstance instance = VoxyAngelicaInstance.getInstance();
        if (instance != null) {
            instance.shutdown();
        }
    }

    private static int packChunk(int x, int z) {
        return (x & 0xFFFF) | ((z & 0xFFFF) << 16);
    }

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        //Only plate the LOD data from the client world that we actually render
        if (!event.world.isRemote) {
            return;
        }
        Set<Integer> coords = this.pendingChunks.computeIfAbsent(event.world, k -> new HashSet<>());
        coords.add(packChunk(event.getChunk().xPosition, event.getChunk().zPosition));
    }

    @SubscribeEvent
    public void onChunkPopulate(PopulateChunkEvent.Post event) {
        //Trees/decorations were just placed: drop the coord from the
        //pregenerator's done set so the next sweep re-ingests the populated
        //chunk into the LODs. (Pregenerator only fills the overworld ring.)
        if (event.world == null || event.world.isRemote) {
            return;
        }
        if (event.world.provider.dimensionId != 0) {
            return;
        }
        this.pregenerator.invalidateChunk(event.chunkX, event.chunkZ);
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event.world.isRemote) {
            this.pendingChunks.remove(event.world);
            shutdownRenderSystem();
            VoxyWorldFrameBufferBridge.free();
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            this.pregenerator.tick();
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        final World activeWorld = mc.theWorld;
        if (activeWorld == null) {
            return;
        }
        final VoxyAngelicaInstance instance = VoxyAngelicaInstance.getInstance();
        if (instance == null || !instance.isRunning()) {
            return;
        }

        //Must run on EVERY client tick, not just while chunks are queued: this
        //is what republishes the in-game render distance to voxy. With the old
        //early `pendingChunks.isEmpty()` return the render system stopped being
        //maintained as soon as the initial chunk burst settled, so a later
        //"Render Distance" change never reached IBoundStore (and voxy kept fog
        //and fade ranges from the stale value).
        this.ensureRenderSystem(instance, activeWorld);

        if (this.pendingChunks.isEmpty()) {
            if ((this.statsTickCounter++ % 200) == 0) {
                this.logStats(instance);
            }
            return;
        }

        Iterator<Map.Entry<World, Set<Integer>>> it = this.pendingChunks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<World, Set<Integer>> entry = it.next();
            final World world = entry.getKey();
            if (world != activeWorld) {
                it.remove();
                continue;
            }
            Set<Integer> coords = entry.getValue();
            Iterator<Integer> cit = coords.iterator();
            while (cit.hasNext()) {
                int packed = cit.next();
                int cx = (short) packed;
                int cz = (short) (packed >>> 16);
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded) {
                    continue;//Not loaded yet, try again next tick
                }
                cit.remove();
                this.ingest(instance, world, chunk);
            }
        }

        //TEMP diagnostics: periodic worker-state summary (ingest queue, mesh
        //queue/fails, geometry use, engine sections). The F3 overlay hook was
        //never ported, so the log is the only window into worker responses.
        if ((this.statsTickCounter++ % 200) == 0) {
            this.logStats(instance);
        }
    }

    //TEMP diagnostics: blocking readback of the indirect draw buffers (render
    //thread, state-protected). Shows what the GPU was actually told to draw:
    //DRAWS countOpaque/countTranslucent cmd0(count,instance,firstIndex).
    private String readDrawBuffers(VoxyRenderSystem system) {
        com.voxybridge.client.render.GlStateSaver saved = null;
        try {
            saved = new com.voxybridge.client.render.GlStateSaver();
            com.voxybridge.client.core.rendering.Viewport<?> vp = system.getViewport();
            if (!(vp instanceof com.voxybridge.client.core.rendering.section.backend.mdic.MDICViewport)) {
                return "DRAWS: noviewport";
            }
            com.voxybridge.client.core.rendering.section.backend.mdic.MDICViewport mdic =
                (com.voxybridge.client.core.rendering.section.backend.mdic.MDICViewport) vp;
            int[] counts = mapInts(mdic.drawCountCallBuffer.id, 5);
            int[] cmd0 = mapInts(mdic.drawCallBuffer.id, 5);
            if (counts == null || cmd0 == null) {
                return "DRAWS: mapfailed";
            }
            return "DRAWS: counts=[" + counts[0] + "," + counts[1] + "," + counts[2] + "," + counts[3] + ","
                + counts[4] + "] cmd0=[" + cmd0[0] + "," + cmd0[1] + "," + cmd0[2] + "," + cmd0[3] + "," + cmd0[4]
                + "]";
        } catch (Throwable t) {
            return "DRAWS: err " + t;
        } finally {
            if (saved != null) {
                try {
                    saved.restore();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static int[] mapInts(int bufferId, int count) {
        org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, bufferId);
        try {
            java.nio.ByteBuffer mapped =
                org.lwjgl.opengl.GL15.glMapBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER,
                    org.lwjgl.opengl.GL15.GL_READ_ONLY, null);
            if (mapped == null) {
                return null;
            }
            mapped.order(java.nio.ByteOrder.nativeOrder());
            int[] out = new int[count];
            for (int i = 0; i < count; i++) {
                out[i] = mapped.getInt(i * 4);
            }
            org.lwjgl.opengl.GL15.glUnmapBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER);
            return out;
        } finally {
            org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, 0);
        }
    }

    //TEMP diagnostics: player pose + look direction (visibility needs context:
    //VS=0 while staring at a dirt wall is correct occlusion, not a bug).
    private static String playerPose() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc == null || mc.renderViewEntity == null) {
                return "POSE: noview";
            }
            net.minecraft.entity.Entity e = mc.renderViewEntity;
            return "POSE: xyz=" + (int) e.posX + "," + (int) e.posY + "," + (int) e.posZ
                + " yaw=" + (int) e.rotationYaw + " pitch=" + (int) e.rotationPitch;
        } catch (Throwable t) {
            return "POSE: err";
        }
    }

    private void logStats(VoxyAngelicaInstance instance) {
        try {
            java.util.List<String> parts = new java.util.ArrayList<>();
            parts.add(playerPose());
            instance.addDebug(parts);
            VoxyRenderSystem system = VoxyRenderSystem.ACTIVE;
            if (system != null) {
                system.addDebugInfo(parts);
                parts.add(readDrawBuffers(system));
            } else {
                parts.add("renderSystem=null");
            }
            StringBuilder sb = new StringBuilder("VOXYSTATS");
            for (String p : parts) {
                int nl = p.indexOf('\n');
                String oneLine = (nl < 0 ? p : p.substring(0, nl)).replace('\n', ' ');
                sb.append(" | ").append(oneLine);
            }
            Logger.info(sb.toString());
        } catch (Throwable t) {
            Logger.error("Voxy stats logging failed", t);
        }
    }

    private void ingest(VoxyAngelicaInstance instance, World world, Chunk chunk) {
        try {
            WorldIdentifier id = WorldIdentifier.of(world);
            if (id == null) {
                return;
            }
            WorldEngine engine = instance.getOrCreate(id);
            if (engine == null) {
                return;
            }
            instance.getIngestService().enqueueIngest(engine, chunk);
        } catch (Exception e) {
            Logger.error("VoxyAngelica chunk ingest failed", e);
        }
    }

    //Creates the render system once the engine of the active world exists, and
    //keeps the render distances in sync with the in-game settings.
    private void ensureRenderSystem(VoxyAngelicaInstance instance, World world) {
        VoxyRenderSystem system = VoxyRenderSystem.ACTIVE;
        WorldEngine engine = null;
        try {
            WorldIdentifier id = WorldIdentifier.of(world);
            if (id != null) {
                engine = instance.getNullable(id);
            }
        } catch (Exception e) {
            Logger.error("VoxyAngelica render system lookup failed", e);
            return;
        }
        if (engine == null || !engine.isLive()) {
            return;
        }
        if (system != null && system.getEngine() != engine) {
            shutdownRenderSystem();
            system = null;
        }
        if (system == null) {
            try {
                VoxyRenderSystem.ACTIVE = new VoxyRenderSystem(engine, instance.getServiceManager());
            } catch (Exception e) {
                Logger.error("VoxyAngelica failed to create render system", e);
            }
            system = VoxyRenderSystem.ACTIVE;
        }
        if (system == null) {
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        IBoundStore.setRenderDistanceBlocks(mc.gameSettings.renderDistanceChunks * 16.0F);
        system.setRenderDistance(VoxyConfig.CONFIG.sectionRenderDistance);
    }

    private static void shutdownRenderSystem() {
        VoxyRenderSystem system = VoxyRenderSystem.ACTIVE;
        VoxyRenderSystem.ACTIVE = null;
        if (system != null) {
            Logger.info("Shutting down voxy render system");
            try {
                system.shutdown();
            } catch (Exception e) {
                Logger.error("VoxyRenderSystem shutdown failed", e);
            }
        }
    }
}