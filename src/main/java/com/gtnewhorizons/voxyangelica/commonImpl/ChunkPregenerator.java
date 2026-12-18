package com.gtnewhorizons.voxyangelica.commonImpl;

import com.gtnewhorizons.voxyangelica.client.config.VoxyConfig;
import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.world.WorldEngine;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

//Generates chunks in the DOF impostor ring around the player (singleplayer/integrated server only)
//and feeds them straight into the voxel engine, bypassing client chunk packets. The client's own
//chunk loading never reaches the impostor ring (server view distance < ring start), leaving holes
//in a fresh world; this pregenerator fills that ring progressively.
//
//Every tick it sweeps a static list of ring offsets (sorted inner->outer) translated to the player's
//CURRENT chunk cell, and generates the first PER_TICK un-done coords it meets. Because the sweep is
//always relative to the moving player and nearest-first, the ring around the player fills in place
//as they travel, instead of draining a stale FIFO of the whole flight path.
public final class ChunkPregenerator {
    //Ring in chunk coords: covers the render shells out to most far end. The static list spans
    //a fixed wide range; a per-tick min radius (vanilla render distance - 1) filters the inner
    //edge so the ring hugs the real world no matter the view distance.
    private static final int MIN_R = 8;
    //44 chunks ~= 700 blocks: covers the LoD render shells (sectionRenderDistance
    //17 x 32 blocks ~= 544) with margin, at ~3x fewer coords than 72.
    private static final int MAX_R = 44;
    private static final int PER_TICK = 3;
    private static final int SCAN_PER_TICK = 4096;
    //Section ingest tasks above this: workers are behind, skip the tick instead
    //of growing the queue unbounded (login flood -> memory + save spam).
    private static final int INGEST_BACKPRESSURE_TASKS = 4000;
    //Forced terrain generation (the only way to fill the ring beyond server
    //view distance): at most one chunk every few ticks, and only while the
    //ingest queue is nearly empty, so the server tick stays playable.
    private static final int FORCE_GEN_EVERY_TICKS = 3;
    private static final int FORCE_GEN_BACKPRESSURE_TASKS = 1000;
    private long tickCounter;
    private static final long LOG_INTERVAL_TICKS = 20;

    //All ring offsets (dx,dz) with MIN_R <= chebyshev(|dx|,|dz|) <= MAX_R, inner shells first.
    private static final int[][] OFFSETS = buildOffsets();
    private static final int OFFSET_COUNT = OFFSETS.length;

    private static int[][] buildOffsets() {
        final Set<Long> seen = new HashSet<>();
        final List<int[]> out = new ArrayList<>();
        for (int r = MIN_R; r <= MAX_R; r++) {
            for (int a = -r; a <= r; a++) {
                addShell(out, seen, a, -r);
                addShell(out, seen, a, r);
                addShell(out, seen, -r, a);
                addShell(out, seen, r, a);
            }
        }
        return out.toArray(new int[0][]);
    }

    private static void addShell(List<int[]> out, Set<Long> seen, int dx, int dz) {
        final long key = (Integer.toUnsignedLong(dx) & 0xFFFFFFFFL) | (Integer.toUnsignedLong(dz) << 32);
        if (seen.add(key)) {
            out.add(new int[]{dx, dz});
        }
    }

    private final LongOpenHashSet done = new LongOpenHashSet();
    private World activeWorld;
    private int scanCursor;
    private long totalEnqueued;
    private long logCounter;
    private long perSecAccum;
    private boolean disabledLogged;

    public void tick() {
        try {
            this.tick0();
        } catch (Throwable t) {
            Logger.error("Voxy pregen crashed", t);
        }
    }

    private void tick0() {
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) {
            this.stats("noMinecraft");
            return;
        }
        final IntegratedServer server = mc.getIntegratedServer();
        if (server == null) {
            this.stats("noIntegratedServer");
            return;
        }
        final VoxyAngelicaInstance instance = VoxyAngelicaInstance.getInstance();
        if (instance == null || !instance.isRunning()) {
            this.stats("instanceNotRunning");
            return;
        }
        final World overworld = server.worldServerForDimension(0);
        if (overworld == null) {
            this.stats("noOverworld");
            return;
        }
        if (this.activeWorld != overworld) {
            //Different world (or world re-created): chunk coords must not carry over
            this.activeWorld = overworld;
            this.done.clear();
            this.scanCursor = 0;
            this.totalEnqueued = 0;
            this.logCounter = 0;
            Logger.info("Voxy pregen world changed, resetting");
        }

        final EntityPlayer player = this.findPlayer(overworld);
        if (player == null) {
            this.stats("noPlayer");
            return;
        }

        final int pcx = (int) Math.floor(player.posX) >> 4;
        final int pcz = (int) Math.floor(player.posZ) >> 4;

        //Start the ring just inside the vanilla render distance (like the renderer's shells) so
        //the LOD data is present right where the real world ends.
        final int minR = Math.max(1, (mc.gameSettings != null ? mc.gameSettings.renderDistanceChunks : 16) - 1);

        final WorldEngine engine = instance.getOrCreate(WorldIdentifier.of(overworld));
        if (engine == null || !engine.isLive()) {
            this.stats("engineNotLive");
            return;
        }

        if (!VoxyConfig.CONFIG.ingestEnabled) {
            this.stats("ingestDisabled");
            return;
        }
        if (!VoxyConfig.CONFIG.enablePregenerator) {
            this.stats("pregenDisabled");
            return;
        }
        if (instance.getIngestService().getTaskCount() > INGEST_BACKPRESSURE_TASKS) {
            this.stats("backpressure");
            return;
        }

        //Sweep the ring offsets translated to the player's current cell, nearest-first by shell.
        //Done coords are skipped (cheap lookup); the first PER_TICK unfinished coords get generated.
        int gen = 0;
        int scanned = 0;
        //Slow background generation for the ring beyond server view distance
        //(those chunks never load on their own): one forced gen per few ticks.
        boolean wantForcedGen = (this.tickCounter++ % FORCE_GEN_EVERY_TICKS) == 0
            && instance.getIngestService().getTaskCount() <= FORCE_GEN_BACKPRESSURE_TASKS;
        final int n = OFFSET_COUNT;
        for (int i = 0; i < n && scanned < SCAN_PER_TICK; i++) {
            final int[] off = OFFSETS[(this.scanCursor + i) % n];
            scanned++;
            final int cheb = Math.max(Math.abs(off[0]), Math.abs(off[1]));
            if (cheb < minR) {
                continue;
            }
            final int cx = pcx + off[0];
            final int cz = pcz + off[1];
            if (this.done.contains(pack(cx, cz))) {
                continue;
            }
            if (gen >= PER_TICK) {
                continue;
            }
            //Free path first: ingest chunks the server already has (spawn flow,
            //exploration) with zero generation cost.
            boolean haveChunk = overworld.getChunkProvider().chunkExists(cx, cz);
            if (!haveChunk && !wantForcedGen) {
                continue;
            }
            final Chunk chunk = overworld.getChunkFromChunkCoords(cx, cz);
            if (!haveChunk) {
                //This tick's single forced generation (may take a while: terrain
                //+ features + lighting on the server thread, hence the strict rate).
                wantForcedGen = false;
            }
            if (chunk != null && chunk.isChunkLoaded) {
                //Unpopulated chunks have terrain but no decorations (trees, leaves,
                //tall grass): baking them now freezes a bald copy into the LODs
                //forever, since the coord would be marked done. Skip and retry on a
                //later sweep; PopulateChunkEvent.Post invalidates just-populated
                //coords so they get re-ingested promptly.
                if (!chunk.isTerrainPopulated) {
                    continue;
                }
                instance.getIngestService().enqueueIngest(engine, chunk);
                this.done.add(pack(cx, cz));
                gen++;
                this.totalEnqueued++;
                this.perSecAccum++;
            }
        }
        this.scanCursor = (this.scanCursor + SCAN_PER_TICK) % n;
        this.stats("ok");
    }

    private EntityPlayer findPlayer(World world) {
        final Minecraft mc = Minecraft.getMinecraft();
        final String name = mc != null && mc.getSession() != null ? mc.getSession().getUsername() : null;
        if (name != null) {
            final EntityPlayer byName = world.getPlayerEntityByName(name);
            if (byName != null) {
                return byName;
            }
        }
        //Fallback: singleplayer always has exactly one server-side player
        if (!world.playerEntities.isEmpty()) {
            final Object first = world.playerEntities.get(0);
            if (first instanceof EntityPlayer p) {
                return p;
            }
        }
        return null;
    }

    private static long pack(int cx, int cz) {
        return (Integer.toUnsignedLong(cx) & 0xFFFFFFFFL) | (Integer.toUnsignedLong(cz) << 32);
    }

    //Drops a coord from the done set so the next sweep re-ingests it. Called
    //when a chunk finishes populating (trees/decorations placed after our
    //first ingest) — server thread only, same thread as tick().
    public void invalidateChunk(int cx, int cz) {
        this.done.remove(pack(cx, cz));
    }

    private void stats(String state) {
        //Disabled states are steady: log once instead of every second.
        if (state.equals("pregenDisabled") || state.equals("ingestDisabled")) {
            if (!this.disabledLogged) {
                this.disabledLogged = true;
                Logger.info("Voxy pregen state=" + state + " (pregenerator idle)");
            }
            return;
        }
        this.disabledLogged = false;
        this.logCounter++;
        if (this.logCounter >= LOG_INTERVAL_TICKS) {
            this.logCounter = 0;
            Logger.info("Voxy pregen state=" + state + " done=" + this.done.size()
                + " totalEnqueued=" + this.totalEnqueued + " perSec=" + this.perSecAccum);
            this.perSecAccum = 0;
        }
    }
}