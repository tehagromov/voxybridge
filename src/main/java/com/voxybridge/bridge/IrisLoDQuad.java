package com.voxybridge.bridge;

/**
 * Decodes one 8 byte Voxy LoD quad (the value the section mesher writes into
 * its geometry buffer) into the fields a shader pack needs: the four corner
 * positions in section space, the face and axis, the model id and the packed
 * light.
 *
 * <p>The bit layout is the one {@code RenderDataFactory.Mesher.emitQuad} and
 * {@code packPartialQuadData} write:
 * <pre>
 * bits  0..2   face = axis * 2 + side (0/1 = Y, 2/3 = Z, 4/5 = X, 6/7 = cross)
 * bits  3..6   length - 1
 * bits  7..10  width - 1
 * bits 11..25  three 5 bit block coordinates, order depends on the axis
 * bits 26..45  model id
 * bits 46..54  light (9 bits: sky and block light as the chunk mesher stores them)
 * bits 55..61  biome id
 * </pre>
 *
 * <p>Positions are in section space, 0..32 blocks. No GL, no Angelica classes,
 * so the result can be passed straight to {@link IrisQuadWriter}.
 */
public final class IrisLoDQuad {

    public static final int AXIS_Y = 0;
    public static final int AXIS_Z = 1;
    public static final int AXIS_X = 2;

    /** Four corners, xyz each, in section space. */
    public final float[] positions = new float[12];
    public final int face;
    public final int axis;
    public final int side;
    public final boolean cross;
    public final int modelId;
    public final int light;
    public final int biomeId;

    private IrisLoDQuad(long quad) {
        this.face = (int) (quad & 7L);
        this.cross = this.face >= 6;
        this.axis = this.face >> 1;
        this.side = this.face & 1;
        this.modelId = (int) ((quad >>> 26) & 0xFFFFFL);
        this.light = (int) (quad >>> 46) & 0x1FF;
        this.biomeId = (int) (quad >>> 55) & 0x7F;

        final int length = (int) ((quad >>> 3) & 0xFL) + 1;
        final int width = (int) ((quad >>> 7) & 0xFL) + 1;

        if (this.cross) {
            final int x = (int) (quad >>> 21) & 31;
            final int y = (int) (quad >>> 16) & 31;
            final int z = (int) (quad >>> 11) & 31;
            //Two diagonal planes of a one block plant, face 6 along +x/+z,
            //face 7 along -x/+z.
            final float s = (this.face == 6) ? 0.0f : 1.0f;
            corner(0, x + s, y, z + 0.0f);
            corner(1, x + s, y + 1.0f, z + 1.0f);
            corner(2, x + 1.0f - s, y + 1.0f, z + 1.0f);
            corner(3, x + 1.0f - s, y, z + 0.0f);
            return;
        }

        //Same decoding emitQuad uses when it leaves the buffer: the plane
        //coordinate is auxPos, the two in-plane ones are x and z.
        final int a = (int) (quad >>> 11) & 31;
        final int b = (int) (quad >>> 16) & 31;
        final int c = (int) (quad >>> 21) & 31;

        final int u0;
        final int v0;
        final int plane;
        switch (this.axis) {
            case AXIS_Y:
                u0 = c; v0 = a; plane = b;
                break;
            case AXIS_Z:
                u0 = c; v0 = b; plane = a;
                break;
            default:
                u0 = a; v0 = b; plane = c;
                break;
        }
        final int u1 = u0 + length;
        final int v1 = v0 + width;
        //The face sits on the block boundary: side 0 is the low side, side 1
        //the high side of the block in this axis.
        final int p = plane + (this.side == 0 ? 0 : 1);

        switch (this.axis) {
            case AXIS_Y:
                corner(0, u0, p, v0);
                corner(1, u0, p, v1);
                corner(2, u1, p, v1);
                corner(3, u1, p, v0);
                break;
            case AXIS_Z:
                corner(0, u0, v0, p);
                corner(1, u0, v1, p);
                corner(2, u1, v1, p);
                corner(3, u1, v0, p);
                break;
            default:
                corner(0, p, v0, u0);
                corner(1, p, v1, u0);
                corner(2, p, v1, u1);
                corner(3, p, v0, u1);
                break;
        }
    }

    public static IrisLoDQuad decode(long quad) {
        return new IrisLoDQuad(quad);
    }

    private void corner(int i, float x, float y, float z) {
        this.positions[i * 3] = x;
        this.positions[i * 3 + 1] = y;
        this.positions[i * 3 + 2] = z;
    }

    /** Outward normal of the face, unit length. Crosses return +Y. */
    public float[] normal() {
        final float[] n = new float[3];
        if (this.cross) {
            n[1] = 1.0f;
            return n;
        }
        final float s = this.side == 0 ? -1.0f : 1.0f;
        switch (this.axis) {
            case AXIS_Y: n[1] = s; break;
            case AXIS_Z: n[2] = s; break;
            default: n[0] = s; break;
        }
        return n;
    }
}
