package com.gtnewhorizons.voxyangelica.client.core.model;

import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL43;

import net.minecraft.block.Block;
import net.minecraft.block.BlockGlass;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockTallGrass;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.BlockLeavesBase;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.BlockVine;
import net.minecraft.block.BlockLilyPad;
import net.minecraft.init.Blocks;
import net.minecraft.util.IIcon;

import com.gtnewhorizons.voxyangelica.common.Logger;
import com.gtnewhorizons.voxyangelica.common.voxelization.Mapper;

//1.7.10 model bakery (v1): bakes flat 16x16 face icons per block state into the
//model-store atlas (48x32 tiles: six faces in DOWN,UP,NORTH,SOUTH,WEST,EAST
//order) plus BlockModel structs and mesher metadata. No software rasterizer:
//the section mesher is voxel-based, so flat face textures are faithful.
//Baking itself is cheap icon copies and runs synchronously on the requesting
//(mesh worker) thread; GL uploads are queued and drained by tick() on the
//render thread.
public class ClientModelBakery implements ModelBakerySubsystem {
    private static final int FACE_SIZE = ModelConstants.MODEL_TEXTURE_SIZE;
    private static final int TILE_W = ModelStore.ATLAS_TILE_W;
    private static final int TILE_H = ModelStore.ATLAS_TILE_H;
    private static final int MAX_UPLOADS_PER_TICK = 24;
    private static final long MIP_REGEN_MIN_INTERVAL_NS = 500_000_000L;

    //Fixed plains-ish tint colours for tintable blocks (no biome LUT in v1)
    //Biome-driven tints are table indices now (see BiomeColours), so grass and
    //foliage no longer have one hard-coded colour. Lily pad is the only block
    //with a fixed tint in vanilla (BlockLilyPad#colorMultiplier).
    private static final int TINT_LILY = 2129968;

    private final ModelStore store;
    private final Mapper mapper;
    //blockId -> client model id (-1 = not baked, 0 = air/no model, >0 = model).
    //Grown on demand: the mapper registers states lazily during ingest.
    private volatile int[] rawModelIds;
    private volatile long[] metadataCache;
    private int nextClientId = 1;
    private int bakedCount;
    private boolean idSpaceExhaustedLogged;
    //Number of mapper biomes the GPU colour LUT currently covers (-1 = never
    //uploaded). Biomes are registered lazily as new terrain is ingested; a LUT
    //built only once left every later biome at the white "untinted" default,
    //so grass/leaves there rendered grey. Rebuilt on the render thread whenever
    //the mapper has more biomes than the uploaded table covers.
    private volatile int uploadedBiomeCount = -1;

    private final Object bakeLock = new Object();

    private static final class TileUpload {
        final int blockId;
        final int clientId;
        final int[] tilePixels;

        TileUpload(int blockId, int clientId, int[] tilePixels) {
            this.blockId = blockId;
            this.clientId = clientId;
            this.tilePixels = tilePixels;
        }
    }

    private final ConcurrentLinkedDeque<TileUpload> uploadQueue = new ConcurrentLinkedDeque<>();
    private final IntBuffer modelStructScratch = BufferUtils.createIntBuffer(16);
    private long lastMipRegenNs;

    //TEMP GL audit: set by /voxymodels, consumed by tick() on the render thread
    //(server commands have no GL context). Reads back atlas mip 3 (whole level
    //is 6MB) and averages each model tile: proves what GL really holds vs RAM.
    private volatile boolean wantGlAudit;
    private volatile java.util.List<String> glAuditLines;

    //CPU copy of the stitched terrain atlas (mip 0, RGBA ints), captured on the
    //render thread. Icon pixels are cut out of it by icon UVs, which works for
    //ANY IIcon implementation (notably MCPatcher CTM wrappers, which are not
    //TextureAtlasSprite instances and carry no readable pixel arrays).
    private volatile int[] atlasCopy;
    private volatile int atlasCopyW;
    private volatile int atlasCopyH;
    private volatile int capturedAtlasTexId = -1;

    public ClientModelBakery(Mapper mapper) {
        this.mapper = mapper;
        this.store = new ModelStore();
        int initial = Math.max(16, mapper.getBlockStateCount());
        this.rawModelIds = new int[initial];
        Arrays.fill(this.rawModelIds, -1);
        this.rawModelIds[0] = 0;
        this.metadataCache = new long[ModelConstants.MAX_MODELS];
        Logger.info("Client model bakery created (1.7.10 icon baker)");
    }

    @Override
    public ModelStore getStore() {
        return this.store;
    }

    //Proactive growth for lazily registered mapper states (wired to
    //Mapper.setStateCallback). Without this the id table races growth.
    public void ensureCapacity(int blockId) {
        this.rawIdsGrow(blockId);
    }

    private int[] rawIdsGrow(int blockId) {        int[] ids = this.rawModelIds;
        if (blockId < ids.length) {
            return ids;
        }
        synchronized (this.bakeLock) {
            ids = this.rawModelIds;
            if (blockId < ids.length) {
                return ids;
            }
            int[] grown = new int[Math.max(blockId + 1, ids.length * 2)];
            Arrays.fill(grown, -1);
            System.arraycopy(ids, 0, grown, 0, ids.length);
            this.rawModelIds = grown;
            return grown;
        }
    }

    @Override
    public void tick(long totalBudget) {
        this.ensureAtlasCaptured();
        this.ensureBiomeColours();
        if (this.wantGlAudit) {
            this.wantGlAudit = false;
            this.performGlAudit();
        }
        long start = System.nanoTime();
        int done = 0;
        TileUpload up;
        while (done < MAX_UPLOADS_PER_TICK && (up = this.uploadQueue.poll()) != null) {
            this.uploadTile(up);
            done++;
            if (System.nanoTime() - start > totalBudget) {
                break;
            }
        }
        if (done > 0) {
            long now = System.nanoTime();
            if (now - this.lastMipRegenNs > MIP_REGEN_MIN_INTERVAL_NS) {
                this.lastMipRegenNs = now;
                this.store.getAtlas().generateMipmaps();
            }
        }
    }

    //Render thread only (needs GL context): snapshots the whole blocks atlas
    //once per texture id (covers stitch + resource reloads).
    private void ensureAtlasCaptured() {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc == null || mc.getTextureManager() == null) {
                return;
            }
            net.minecraft.client.renderer.texture.ITextureObject tex =
                mc.getTextureManager().getTexture(net.minecraft.client.renderer.texture.TextureMap.locationBlocksTexture);
            if (!(tex instanceof net.minecraft.client.renderer.texture.AbstractTexture)) {
                return;
            }
            int texId = ((net.minecraft.client.renderer.texture.AbstractTexture) tex).getGlTextureId();
            if (texId != 0 && texId == this.capturedAtlasTexId) {
                return;
            }
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, texId);
            int w = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
            int h = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
            if (w <= 0 || h <= 0 || w > 8192 || h > 8192) {
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
                return;
            }
            IntBuffer buf = BufferUtils.createIntBuffer(w * h);
            org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0,
                org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
            int[] pixels = new int[w * h];
            buf.get(pixels);
            this.atlasCopy = pixels;
            this.atlasCopyW = w;
            this.atlasCopyH = h;
            this.capturedAtlasTexId = texId;
            Logger.info("Voxy bakery: captured terrain atlas " + w + "x" + h + " tex=" + texId);
        } catch (Throwable t) {
            Logger.error("Voxy bakery: atlas capture failed", t);
        }
    }

    public void requestGlAudit() {
        this.wantGlAudit = true;
    }

    public java.util.List<String> takeGlAuditLines() {
        java.util.List<String> lines = this.glAuditLines;
        this.glAuditLines = null;
        return lines;
    }

    //Render thread only. Reads atlas mip 3 and averages the 6x4 tile of every
    //baked model: VOXYGLTILE blockId name avgHex. Compare with VOXYMODELS RAM.
    private void performGlAudit() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            int level = 3;
            int lw = Math.max(1, ModelStore.ATLAS_W >> level);
            int lh = Math.max(1, ModelStore.ATLAS_H >> level);
            int tileW = Math.max(1, ModelStore.ATLAS_TILE_W >> level);
            int tileH = Math.max(1, ModelStore.ATLAS_TILE_H >> level);
            out.add("atlasLevel=" + level + " " + lw + "x" + lh + " tile=" + tileW + "x" + tileH);
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, this.store.getAtlas().id);
            IntBuffer buf = BufferUtils.createIntBuffer(lw * lh);
            org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, level,
                org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0);
            int[] px = new int[lw * lh];
            buf.get(px);
            int[] ids = this.rawModelIds;
            int n = 0;
            for (int blockId = 0; blockId < ids.length && n < 60; blockId++) {
                int clientId = ids[blockId];
                if (clientId <= 0) {
                    continue;
                }
                n++;
                int tx = (clientId & 0xFF) * tileW;
                int ty = ((clientId >> 8) & 0xFF) * tileH;
                long r = 0, g = 0, b = 0;
                int cnt = 0;
                for (int y = 0; y < tileH && ty + y < lh; y++) {
                    for (int x = 0; x < tileW && tx + x < lw; x++) {
                        int p = px[(ty + y) * lw + tx + x];
                        r += p & 0xFF;
                        g += (p >> 8) & 0xFF;
                        b += (p >> 16) & 0xFF;
                        cnt++;
                    }
                }
                String rgb = cnt == 0 ? "empty"
                    : String.format("%02X%02X%02X", (int) (r / cnt), (int) (g / cnt), (int) (b / cnt));
                out.add("gl blockId=" + blockId + " clientId=" + clientId + " avg=" + rgb);
            }
        } catch (Throwable t) {
            out.add("audit failed: " + t);
        }
        this.glAuditLines = out;
    }

    //Render thread only. Re-uploads the biome tint LUT when the mapper has
    //registered new biomes (and does the initial upload once a world is loaded,
    //so the resource-pack colourisers are cooked first).
    private void ensureBiomeColours() {
        try {
            int count = this.mapper.getBiomeEntries().length;
            if (count != this.uploadedBiomeCount && count > 0) {
                this.uploadedBiomeCount = count;
                this.store.uploadBiomeColours(this.mapper);
            }
        } catch (Throwable t) {
            Logger.warn("BiomeColours refresh failed: " + t);
        }
    }

    private void uploadTile(TileUpload up) {
        //Atlas colour tile (RGBA ints)
        IntBuffer pixels = BufferUtils.createIntBuffer(up.tilePixels.length);
        pixels.put(up.tilePixels);
        pixels.flip();
        this.store.getAtlas().uploadSub(ModelStore.tileX(up.clientId), ModelStore.tileY(up.clientId), TILE_W, TILE_H, pixels);
        //BlockModel struct (16 uints = 64 bytes) for modelData[clientId]
        int[] faceData = this.faceDataFor(up.blockId);
        IntBuffer s = this.modelStructScratch;
        s.clear();
        s.put(faceData, 0, 6);
        s.put(this.flagsFor(up.blockId));
        s.put(this.colourTintFor(up.blockId));
        s.put(0);
        s.put(Float.floatToIntBits(this.heightFor(up.blockId)));
        while (s.hasRemaining()) {
            s.put(0);
        }
        s.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, this.store.getModelBuffer());
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, (long) up.clientId * ModelConstants.MODEL_SIZE, s);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        //Publish last: the mesher retries until the id appears
        this.rawModelIds[up.blockId] = up.clientId;
    }

    //Recomputed at upload from the block (cheap); kept out of the queue item.
    private int[] faceDataFor(int blockId) {
        return this.bakedFaceData.get(blockId);
    }

    private int flagsFor(int blockId) {
        return this.bakedFlags.get(blockId);
    }

    private int colourTintFor(int blockId) {
        return this.bakedTint.get(blockId);
    }

    //BlockModel.height: 1 for a full cube, less for a squashed layer block.
    private float heightFor(int blockId) {
        final Float h = this.bakedHeight.get(blockId);
        return h == null ? 1.0f : h;
    }

    //Per-block bake scratch, indexed by blockId. Concurrent maps: written on
    //mesh worker threads (bake), read on the render thread (upload).
    //Kept tile pixels double as post-mortem diagnostics (see debugTileLines).
    private final java.util.concurrent.ConcurrentMap<Integer, int[]> bakedTiles =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<Integer, int[]> bakedFaceData =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<Integer, Integer> bakedFlags =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<Integer, Integer> bakedTint =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentMap<Integer, Float> bakedHeight =
        new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void shutdown() {
        this.uploadQueue.clear();
        this.store.free();
    }

    @Override
    public void addBiome(Mapper.BiomeEntry biomeEntry) {
    }

    @Override
    public void addDebugData(List<String> debug) {
        debug.add("IF/MC: " + this.bakedCount + ", " + this.uploadQueue.size());
    }

    @Override
    public boolean areQueuesEmpty() {
        return this.uploadQueue.isEmpty();
    }

    @Override
    public IModelManager factory() {
        return new IModelManager() {
            @Override
            public int[] _unsafeRawAccess() {
                return rawModelIds;
            }

            @Override
            public long getModelMetadataFromClientId(int clientId) {
                long[] cache = metadataCache;
                if (clientId <= 0 || clientId >= cache.length) {
                    return 0;
                }
                return cache[clientId];
            }

            @Override
            public int getFluidClientStateId(int clientBlockStateId) {
                return clientBlockStateId;
            }

            @Override
            public int getModelId(int blockId) {
                int[] ids = rawModelIds;
                if (blockId < 0 || blockId >= ids.length) {
                    return -1;
                }
                return ids[blockId];
            }

            @Override
            public boolean hasModelForBlockId(int blockId) {
                return getModelId(blockId) >= 0;
            }
        };
    }

    @Override
    public void requestBlockBake(int blockId) {
        if (blockId <= 0) {
            return;
        }
        int[] ids = this.rawIdsGrow(blockId);
        if (ids[blockId] != -1) {
            return;
        }
        synchronized (this.bakeLock) {
            ids = this.rawModelIds;
            if (ids[blockId] != -1) {
                return;
            }
            this.bakeBlock(blockId);
        }
    }

    private void bakeBlock(int blockId) {
        Mapper.BlockStateKey key;
        try {
            key = this.mapper.getBlockStateFromBlockId(blockId);
        } catch (Throwable t) {
            this.rawModelIds[blockId] = 0;
            return;
        }
        Block block = key == null ? null : key.block;
        int meta = key == null ? 0 : key.meta;
        if (block == null || block == Blocks.air) {
            this.rawModelIds[blockId] = 0;
            return;
        }
        if (this.nextClientId >= ModelConstants.MAX_MODELS) {
            if (!this.idSpaceExhaustedLogged) {
                this.idSpaceExhaustedLogged = true;
                Logger.error("Model id space exhausted, skipping further bakes");
            }
            this.rawModelIds[blockId] = 0;
            return;
        }
        int clientId = this.nextClientId++;

        int[] tile = new int[TILE_W * TILE_H];
        int[] faceData = new int[6];
        boolean opaque = false;
        boolean translucent = false;
        boolean fluid = false;
        boolean cullsSame = false;
        boolean tinted = false;
        boolean cross = false;
        float blockHeight = 1.0f;
        int light = 0;
        try {
            opaque = block.isOpaqueCube();
            translucent = block.getRenderBlockPass() == 1;
            fluid = block instanceof BlockLiquid;
            //Vanilla renders render-type 1 as two diagonal planes
            //(RenderBlocks#renderCrosses). Such blocks are NOT cubes: the
            //mesher emits them as face 6/7 quads, so they must not be flagged
            //opaque (they would still cube-mesh as neighbours' occluders).
            cross = !opaque && isCrossRendered(block);
            //Non-full-cube layers keep their cube quads but are squashed to their
            //real height by the vertex shader. Meshed as a full cube they covered
            //the terrain with solid white blocks; as a bare flat plate they lost
            //their sides altogether.
            //Snow layer: 2*(1+meta&7)/16 blocks (1/8 .. 1, see BlockSnow).
            //Carpet: always 1/16.
            if (block instanceof net.minecraft.block.BlockSnow) {
                blockHeight = 2.0f * (1 + (meta & 7)) / 16.0f;
            } else if (block instanceof net.minecraft.block.BlockCarpet) {
                blockHeight = 1.0f / 16.0f;
            }
            if (blockHeight < 0.999f) {
                Logger.info("VOXYLAYER blockId=" + blockId + " meta=" + (meta & 7)
                    + " height=" + blockHeight);
            }
            //Upstream derives this from blockState.skipRendering(itself): any
            //block fully self-culling (glass, leaves, fluids vs themselves).
            //Water/lava MUST be here, otherwise adjacent water sections never
            //cull their shared border and every section draws side walls: the
            //visible grid over the whole ocean.
            cullsSame = block instanceof BlockGlass
                || block instanceof BlockLeavesBase
                || block instanceof BlockLiquid;
            light = Math.max(0, Math.min(15, block.getLightValue()));
            int tintColour = tintColourFor(block, meta);
            tinted = tintColour != -1;
            //Biome-coloured blocks store a LUT base instead of an RGB literal;
            //the shader then picks colourData[base + quadBiomeId]. Flag it so
            //quad_util.glsl takes the LUT path instead of using the raw value
            //as the tint itself.
            final boolean biomeTint = BiomeColours.isBiomeTableTint(tintColour);
            for (int face = 0; face < 6; face++) {
                int[] facePixels = bakeFace(block, face, meta);
                //Tile grid MUST match quads.frag getBaseUV face offset
                //(face>>1, face&1): 0->(0,0) 1->(0,1) 2->(1,0) 3->(1,1)
                //4->(2,0) 5->(2,1). Row-major (face%3, face/3) is WRONG.
                blitFace(tile, facePixels, (face >> 1) * FACE_SIZE, (face & 1) * FACE_SIZE);
                int tintState = 0;
                if (tinted) {
                    int gray = countGray(facePixels);
                    if (gray >= 250) {
                        tintState = 2;
                    } else if (gray >= 12) {
                        tintState = 1;
                    }
                }
                int cutout = hasTransparency(facePixels) ? 1 : 0;
                //Full-face bounds {minX,maxX,minY,maxY} = {0,15,0,15} packed
                //as nibbles (matches computeBounds + extractFaceSizes which
                //adds (0,1/16,0,1/16)). 0xFFFF would shrink every face to a
                //single corner texel (hollow/broken faces).
                faceData[face] = 0xF0F0 | (cutout << 22) | (tintState << 24);
            }
            this.bakedFaceData.put(blockId, faceData);
            int flags = 0;
            //Cross plants get no directional face shading in vanilla
            //(renderCrosses does not apply the 0.5/0.6/0.8/1.0 face tint).
            if (!fluid && !cross) {
                flags |= 8;
            }
            if (translucent) {
                flags |= 4;
            }
            if (biomeTint) {
                //BlockModel.flagsA bit 1 -> modelHasBiomeLUT()
                flags |= 2;
            }
            if (cross) {
                //BlockModel.flagsA bit 0 -> modelIsCross(). Cross quads are
                //emitted as geometry, not sampled as a cube, so marked here.
                flags |= 1;
            }
            this.bakedFlags.put(blockId, flags);
            this.bakedHeight.put(blockId, blockHeight);
            this.bakedTint.put(blockId, tinted ? tintColour : -1);
        } catch (Throwable t) {
            Logger.error("Failed baking model for blockId " + blockId, t);
            this.rawModelIds[blockId] = 0;
            return;
        }

        long metadata = buildMetadata(faceData, opaque, translucent, fluid, cullsSame, tinted, cross, light);
        this.metadataCache[clientId] = metadata;
        this.uploadQueue.add(new TileUpload(blockId, clientId, tile));
        this.bakedTiles.put(blockId, tile);
        this.bakedCount++;
    }

    //TEMP diagnostics: one line per baked block with per-face average colours
    //(RGB hex). Cap the lines; used by /voxymodels to see what the baker ate.
    public java.util.List<String> debugTileLines(int maxLines) {
        java.util.List<String> out = new java.util.ArrayList<>();
        out.add("baked=" + this.bakedCount + " pendingUpload=" + this.uploadQueue.size());
        int n = 0;
        for (java.util.Map.Entry<Integer, int[]> e : this.bakedTiles.entrySet()) {
            if (n++ >= maxLines) {
                break;
            }
            int blockId = e.getKey();
            String name;
            try {
                Mapper.BlockStateKey key = this.mapper.getBlockStateFromBlockId(blockId);
                name = key == null || key.block == null ? "null"
                    : net.minecraft.block.Block.blockRegistry.getNameForObject(key.block) + ":" + key.meta;
            } catch (Throwable t) {
                name = "err";
            }
            int[] tile = e.getValue();
            StringBuilder sb = new StringBuilder();
            sb.append("model blockId=").append(blockId).append(' ').append(name);
            sb.append(" faces=");
            for (int face = 0; face < 6; face++) {
                int fx = (face >> 1) * FACE_SIZE;
                int fy = (face & 1) * FACE_SIZE;
                long r = 0, g = 0, b = 0;
                for (int y = 0; y < FACE_SIZE; y++) {
                    for (int x = 0; x < FACE_SIZE; x++) {
                        int p = tile[(fy + y) * TILE_W + fx + x];
                        r += p & 0xFF;
                        g += (p >> 8) & 0xFF;
                        b += (p >> 16) & 0xFF;
                    }
                }
                int cnt = FACE_SIZE * FACE_SIZE;
                sb.append(String.format("%02X%02X%02X ", (int) (r / cnt), (int) (g / cnt), (int) (b / cnt)));
            }
            out.add(sb.toString());
        }
        return out;
    }

    //Vanilla render type 1 = RenderBlocks#renderCrosses: two diagonal planes
    //through the block. Mods may return any type from getRenderType(), so this
    //is defensive.
    private static boolean isCrossRendered(Block block) {
        try {
            //Double plants (sunflower, syringa, double tallgrass, fern, rose,
            //peony) use render type 40 and a two-block-tall model, but each
            //half is still a crossed-quad sprite: its own icon per half.
            if (block instanceof net.minecraft.block.BlockDoublePlant) {
                return true;
            }
            return block.getRenderType() == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    //Returns -1 when the block is not tinted, a BiomeColours table base for
    //biome-coloured blocks (the shader adds the quad's biome id), or a literal
    //0xRRGGBB for the rare fixed tint (lily pad).
    private static int tintColourFor(Block block, int meta) {
        if (block instanceof BlockGrass) {
            return BiomeColours.GRASS_BASE;
        }
        if (block instanceof BlockTallGrass) {
            //Tall grass/ferns use the gray base texture multiplied by the
            //biome grass colour; without this they render flat gray.
            return BiomeColours.GRASS_BASE;
        }
        if (block instanceof BlockDoublePlant) {
            //1.7.10 metas: low 3 bits = variant (0 sunflower, 1 syringa,
            //2 grass, 3 fern, 4 rose, 5 peony); bit 3 (meta 8) = upper half.
            //Only the grass/fern variants are biome-tinted.
            int variant = meta & 7;
            if (variant == 2 || variant == 3) {
                return BiomeColours.GRASS_BASE;
            }
            return -1;
        }
        if (block instanceof BlockLeavesBase) {
            return BiomeColours.FOLIAGE_BASE;
        }
        if (block instanceof BlockVine) {
            return BiomeColours.FOLIAGE_BASE;
        }
        if (block instanceof BlockLiquid) {
            //BlockLiquid#colorMultiplier is a biome lookup for water only (lava
            //returns pure white, i.e. no-op, so leave it untinted).
            if (block.getMaterial() == net.minecraft.block.material.Material.water) {
                return BiomeColours.WATER_BASE;
            }
            return -1;
        }
        if (block instanceof BlockLilyPad) {
            //BlockLilyPad#colorMultiplier is a constant, not a biome lookup.
            return TINT_LILY;
        }
        return -1;
    }

    private int[] bakeFace(Block block, int face, int meta) {
        int[] pixels = new int[FACE_SIZE * FACE_SIZE];
        IIcon icon = null;
        if (block instanceof BlockDoublePlant) {
            //Upper half (meta bit 3) uses the top icon, lower half the bottom
            //icon; both halves render as a one-block-tall cross in vanilla.
            try {
                icon = ((BlockDoublePlant) block).func_149888_a((meta & 8) != 0, meta & 7);
            } catch (Throwable ignored) {
            }
        }
        if (icon == null) {
            icon = safeIcon(block, face, meta);
        }
        if (icon == null) {
            icon = safeIcon(block, 2, meta);
        }
        if (!readIcon(icon, pixels, face)) {
            Arrays.fill(pixels, 0xFFFF00FF);
        }
        return pixels;
    }

    private static IIcon safeIcon(Block block, int face, int meta) {
        try {
            return block.getIcon(face, meta);
        } catch (Throwable t) {
            return null;
        }
    }

    //Reads a 16x16 RGBA tile for an icon by cutting its UV rect out of the
    //captured atlas (nearest-scaled). Works for any IIcon implementation.
    //Returns false when unusable (caller falls back to magenta).
    private boolean readIcon(IIcon icon, int[] out, int face) {
        int[] atlas = this.atlasCopy;
        int w = this.atlasCopyW;
        int h = this.atlasCopyH;
        if (icon == null || atlas == null || w <= 0 || h <= 0) {
            return false;
        }
        float u0;
        float u1;
        float v0;
        float v1;
        try {
            u0 = icon.getMinU();
            u1 = icon.getMaxU();
            v0 = icon.getMinV();
            v1 = icon.getMaxV();
        } catch (Throwable t) {
            return false;
        }
        int x0 = Math.max(0, (int) (u0 * w));
        int x1 = Math.min(w, (int) Math.ceil(u1 * w));
        int y0 = Math.max(0, (int) (v0 * h));
        int y1 = Math.min(h, (int) Math.ceil(v1 * h));
        if (x1 <= x0 || y1 <= y0) {
            return false;
        }
        int rw = x1 - x0;
        int rh = y1 - y0;
        //Per-face orientation: the mesh shader maps quad corner-x to +u and
        //corner-y to +v, with corner-x running +X on y/z faces but +Y (up)
        //on x faces, and corner-y running +Y (up) on z faces but +Z (south)
        //on x/y faces. Bake each tile so the image looks upright viewed
        //from outside the face (ix = image-right, iy = image-down):
        //  DOWN/UP(0,1): plain   (u=east=right, v=south=down from above)
        //  NORTH(2): V-flip + U-mirror (u runs east = viewer's left)
        //  SOUTH(3): V-flip (u runs east = viewer's right)
        //  WEST(4): transpose (u runs up, v runs south = viewer's right)
        //  EAST(5): transpose + mirror (u runs up, v runs south = left)
        //V note: atlasCopy row 0 is the GL bottom row (glGetTexImage order),
        //while the shader samples the face bottom at low V, so side faces
        //need the V-flip (grass strip back on top); y faces need it plain.
        for (int y = 0; y < FACE_SIZE; y++) {
            for (int x = 0; x < FACE_SIZE; x++) {
                int ix, iy;
                switch (face) {
                    case 0:
                    case 1:
                        ix = x;
                        iy = y;
                        break;
                    case 2:
                        ix = FACE_SIZE - 1 - x;
                        iy = FACE_SIZE - 1 - y;
                        break;
                    case 3:
                        ix = x;
                        iy = FACE_SIZE - 1 - y;
                        break;
                    case 4:
                        ix = y;
                        iy = FACE_SIZE - 1 - x;
                        break;
                    case 5:
                        ix = FACE_SIZE - 1 - y;
                        iy = FACE_SIZE - 1 - x;
                        break;
                    default:
                        ix = x;
                        iy = y;
                        break;
                }
                int sx = x0 + Math.min(rw - 1, (ix * rw) / FACE_SIZE);
                int sy = y0 + Math.min(rh - 1, (iy * rh) / FACE_SIZE);
                out[y * FACE_SIZE + x] = atlas[sy * w + sx];
            }
        }
        return true;
    }

    private static void blitFace(int[] tile, int[] face, int dx, int dy) {
        for (int y = 0; y < FACE_SIZE; y++) {
            System.arraycopy(face, y * FACE_SIZE, tile, (dy + y) * TILE_W + dx, FACE_SIZE);
        }
    }

    private static boolean hasTransparency(int[] rgba) {
        for (int p : rgba) {
            if (((p >>> 24) & 0xFF) < 255) {
                return true;
            }
        }
        return false;
    }

    private static int countGray(int[] rgba) {
        int n = 0;
        for (int p : rgba) {
            if (alpha(p) < 16) {
                continue;
            }
            //Stored RGBA-packed (see readIcon): R=bits0-7, G=8-15, B=16-23.
            int r = p & 0xFF;
            int g = (p >> 8) & 0xFF;
            int b = (p >> 16) & 0xFF;
            if (Math.abs(r - g) < 10 && Math.abs(g - b) < 10) {
                n++;
            }
        }
        return n;
    }

    //Pixels are stored RGBA-packed (see readIcon): int bits are AABBGGRR.
    private static int alpha(int rgba) {
        return (rgba >>> 24) & 0xFF;
    }

    private static long buildMetadata(int[] faceData, boolean opaque, boolean translucent, boolean fluid,
        boolean cullsSame, boolean tinted, boolean cross, int light) {
        long metadata = 0;
        int faceByte = opaque ? 0b101 : 0;
        for (int face = 0; face < 6; face++) {
            metadata |= (long) faceByte << (8 * face);
        }
        int b6 = 0;
        if (tinted) {
            b6 |= 1;
        }
        if (translucent) {
            b6 |= 2;
        }
        if (fluid) {
            b6 |= 8 | 16;
        }
        if (cullsSame) {
            b6 |= 32;
        }
        if (opaque) {
            b6 |= 64;
        }
        if (cross) {
            b6 |= 128;
        }
        metadata |= (long) b6 << (8 * 6);
        //High nibble of byte 7: byte 6 bit 7 (bit 55) is the cross flag.
        metadata |= (long) (light & 0xF) << 60;
        return metadata;
    }
}
