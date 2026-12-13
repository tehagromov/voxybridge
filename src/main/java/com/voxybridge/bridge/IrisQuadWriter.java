package com.voxybridge.bridge;

import java.nio.ByteBuffer;

/**
 * Writes one quad in Angelica 2.2.53's {@code IrisQuadRelativeChunkVertexType}
 * layout: a 20 byte quad header followed by four 20 byte vertices.
 *
 * <p>Plain byte maths, no Angelica classes, so it can be filled from any
 * thread and checked with a unit test. The rules come from the decompiled
 * {@code QuadRelativeChunkVertex} and its {@code Encoder}: see
 * {@code docs/shader-pack-plan.md} for the table and the source of each value.
 *
 * <p>Layout per quad, {@code HEADER_SIZE} + 4 * {@code VERTEX_SIZE} bytes:
 * <pre>
 * header  0  int  origin x (7 bits) | y (7) | z (7) | shift (3) | section (8)
 * header  4  int  material bits (4) | Iris extension (28)
 * header  8  byte[3]  iris_Normal
 * header 12  byte[4]  at_tangent
 * header 16  ushort[2] mc_midTexCoord
 * vertex  0  ushort[3] position offset, x (16 of 21 bits), y, z
 * vertex  6  ushort    light
 * vertex  8  ushort[2] texture, 16 of the 20 fixed point bits
 * vertex 12  byte[4]   vertex colour (AO)
 * vertex 16  int        the low bits the packed fields lost
 * </pre>
 */
public final class IrisQuadWriter {

    public static final int HEADER_SIZE = 20;
    public static final int VERTEX_SIZE = 20;
    public static final int QUAD_SIZE = HEADER_SIZE + 4 * VERTEX_SIZE;

    private static final float POSITION_SCALE = 1048576.0f;
    private static final float POSITION_MIN = -8388608.0f;
    private static final float POSITION_MAX = 2.5165824E7f;
    private static final int OFFSET_MAX = 0x1FFFFF;
    private static final float TEXTURE_SCALE = 1048576.0f;
    private static final int TEXTURE_MAX = 1048575;
    private static final int AO_UNOCCLUDED = 255;

    //Iris extension field positions inside the 28 bit extension value.
    private static final int BLOCK_OFFSET_SHIFT = 0;
    private static final int LIGHT_SHIFT = 6;
    private static final int RENDER_TYPE_SHIFT = 10;
    private static final int BLOCK_ID_SHIFT = 11;

    private IrisQuadWriter() {}

    /**
     * Writes one quad and returns the offset just past it.
     *
     * @param out          destination buffer, at least {@code offset + QUAD_SIZE} writable
     * @param offset       where the quad starts
     * @param positions    12 floats, four xyz triples, relative to the section
     *                     origin (the same space the chunk mesher uses, which is
     *                     why the 7 bit quad origin can hold them)
     * @param uvs          8 floats, four uv pairs, 0..1
     * @param light        packed sky/block light, as the chunk mesher produces it
     * @param ao           four vertex AO values, 255 means unoccluded
     * @param blockId      block id used by the pack to pick a block model, 16 bits
     * @param renderType   0 for solid, 1 for cutout
     * @param sectionIndex section index, 8 bits
     * @param materialBits Celeritas material bits, 4 bits
     * @return the offset after the quad
     */
    public static int writeQuad(ByteBuffer out, int offset, float[] positions, float[] uvs,
                                int light, byte[] ao, int blockId, int renderType,
                                int sectionIndex, int materialBits) {
        final int[] px = new int[4];
        final int[] py = new int[4];
        final int[] pz = new int[4];
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int i = 0; i < 4; i++) {
            px[i] = quantize(positions[i * 3]);
            py[i] = quantize(positions[i * 3 + 1]);
            pz[i] = quantize(positions[i * 3 + 2]);
            minX = Math.min(minX, px[i]);
            minY = Math.min(minY, py[i]);
            minZ = Math.min(minZ, pz[i]);
            maxX = Math.max(maxX, px[i]);
            maxY = Math.max(maxY, py[i]);
            maxZ = Math.max(maxZ, pz[i]);
        }
        final int originX = encodeOrigin(minX);
        final int originY = encodeOrigin(minY);
        final int originZ = encodeOrigin(minZ);
        final int shift = chooseShift(maxX, maxY, maxZ, originX, originY, originZ);

        final int header = originX | originY << 7 | originZ << 14 | shift << 21
                | (sectionIndex & 0xFF) << 24;
        out.putInt(offset, header);

        final int extension = encodeBlockOffset(originX, 0) << BLOCK_OFFSET_SHIFT
                | (light & 0xF) << LIGHT_SHIFT
                | (renderType & 1) << RENDER_TYPE_SHIFT
                | (blockId & 0xFFFF) << BLOCK_ID_SHIFT;
        out.putInt(offset + 4, (materialBits & 0xF) | extension << 4);
        //iris_Normal and at_tangent stay zero until the face normal is packed
        //here; a zero normal shades as a flat colour, which is enough for the
        //geometry check this writer is built for.
        out.put(offset + 8, (byte) 0);
        out.put(offset + 9, (byte) 0);
        out.put(offset + 10, (byte) 0);
        out.put(offset + 11, (byte) 0);
        for (int i = 12; i < 20; i++) {
            out.put(offset + i, (byte) 0);
        }
        float uSum = 0.0f;
        float vSum = 0.0f;
        for (int i = 0; i < 4; i++) {
            uSum += uvs[i * 2];
            vSum += uvs[i * 2 + 1];
        }
        final float uCenter = uSum * 0.25f * TEXTURE_SCALE;
        final float vCenter = vSum * 0.25f * TEXTURE_SCALE;
        //mc_midTexCoord is 0..1 in 16 bits, unlike the 1/1048576 texture fields
        out.putShort(offset + 16, (short) Math.round(Math.min(1.0f, uCenter / TEXTURE_SCALE) * 65535.0f));
        out.putShort(offset + 18, (short) Math.round(Math.min(1.0f, vCenter / TEXTURE_SCALE) * 65535.0f));

        int vertex = offset + HEADER_SIZE;
        for (int i = 0; i < 4; i++) {
            final int x = encodeOffset(px[i], originX, shift);
            final int y = encodeOffset(py[i], originY, shift);
            final int z = encodeOffset(pz[i], originZ, shift);
            final int u = quantizeTexture(uvs[i * 2] * TEXTURE_SCALE, uCenter);
            final int v = quantizeTexture(uvs[i * 2 + 1] * TEXTURE_SCALE, vCenter);
            out.putShort(vertex, (short) (x >>> 5));
            out.putShort(vertex + 2, (short) (y >>> 5));
            out.putShort(vertex + 4, (short) (z >>> 5));
            out.putShort(vertex + 6, (short) (light & 0xFFFF));
            out.putShort(vertex + 8, (short) (u >>> 4));
            out.putShort(vertex + 10, (short) (v >>> 4));
            final byte shade = ao == null ? (byte) AO_UNOCCLUDED : ao[i];
            out.put(vertex + 12, shade);
            out.put(vertex + 13, shade);
            out.put(vertex + 14, shade);
            out.put(vertex + 15, shade);
            out.putInt(vertex + 16, x & 0x1F | (y & 0x1F) << 5 | (z & 0x1F) << 10
                    | (u & 0xF) << 15 | (v & 0xF) << 19 | 0x7F800000);
            vertex += VERTEX_SIZE;
        }
        return vertex;
    }

    private static int quantize(float value) {
        return Math.round(Math.max(POSITION_MIN, Math.min(POSITION_MAX, value * POSITION_SCALE)));
    }

    private static int encodeOrigin(int min) {
        return Math.max(0, Math.min(127, (min >> 18) + 32));
    }

    private static int originUnits(int origin) {
        return origin - 32 << 18;
    }

    private static int roundToShift(int value, int shift) {
        return shift == 0 ? value : value + (1 << shift - 1) >> shift;
    }

    private static int chooseShift(int maxX, int maxY, int maxZ, int ox, int oy, int oz) {
        for (int shift = 0; shift < 7; shift++) {
            if (roundToShift(maxX, shift) - (originUnits(ox) >> shift) > OFFSET_MAX
                    || roundToShift(maxY, shift) - (originUnits(oy) >> shift) > OFFSET_MAX
                    || roundToShift(maxZ, shift) - (originUnits(oz) >> shift) > OFFSET_MAX) {
                continue;
            }
            return shift;
        }
        return 7;
    }

    private static int encodeOffset(int position, int origin, int shift) {
        return Math.max(0, Math.min(OFFSET_MAX,
                roundToShift(position, shift) - (originUnits(origin) >> shift)));
    }

    /** 1/1048576 fixed point, clamped; keeps quad edges exact around the centre. */
    private static int quantizeTexture(float scaled, float center) {
        final float rounded = scaled < center ? (float) Math.ceil(scaled)
                : (scaled > center ? (float) Math.floor(scaled) : Math.round(scaled));
        return (int) Math.max(0.0f, Math.min(TEXTURE_MAX, rounded));
    }

    private static int quantizeTexture(float scaled) {
        return Math.max(0, Math.min(TEXTURE_MAX, Math.round(scaled)));
    }

    /** Same packing the Iris encoder uses: origin block minus local block + 1, 2 bits. */
    private static int encodeBlockOffset(int origin, int localBlock) {
        return Math.max(0, Math.min(3, (origin - 32 >> 2) - (localBlock & 0xF) + 1));
    }
}
