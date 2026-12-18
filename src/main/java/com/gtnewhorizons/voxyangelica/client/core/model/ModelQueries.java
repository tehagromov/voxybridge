package com.gtnewhorizons.voxyangelica.client.core.model;

//Faithful port of me.cortex.voxy.client.core.model.ModelQueries.
//Metadata long layout: 6 face bytes (by Direction order), then 2 bytes:
// byte6: biomeColoured(1), translucent(2), doubleSided(4), containsFluid(8), isFluid(16), cullsSame(32), fullyOpaque(64)
// byte7: lightEmission (low nibble)
public abstract class ModelQueries {
    public static boolean faceExists(long metadata, int face) {
        return ((metadata >> (8 * face)) & 0xFF) != 0xFF;
    }

    public static boolean faceCanBeOccluded(long metadata, int face) {
        return ((metadata >> (8 * face)) & 0b100) == 0b100;
    }

    public static boolean faceOccludes(long metadata, int face) {
        return faceExists(metadata, face) && ((metadata >> (8 * face)) & 0b1) == 0b1;
    }

    public static boolean faceUsesSelfLighting(long metadata, int face) {
        return ((metadata >> (8 * face)) & 0b1000) != 0;
    }

    public static boolean isDoubleSided(long metadata) {
        return ((metadata >> (8 * 6)) & 4) != 0;
    }

    public static long _isDoubleSided(long metadata) {
        return ((metadata >> (8 * 6 + 2)) & 1L);
    }

    public static boolean isTranslucent(long metadata) {
        return ((metadata >> (8 * 6)) & 2) != 0;
    }

    public static long _isTranslucent(long metadata) {
        return ((metadata >> (8 * 6 + 1)) & 1L);
    }

    public static boolean containsFluid(long metadata) {
        return ((metadata >> (8 * 6)) & 8) != 0;
    }

    public static long _containsFluid(long metadata) {
        return ((metadata >> (8 * 6 + 3)) & 1L);
    }

    public static boolean isFluid(long metadata) {
        return ((metadata >> (8 * 6)) & 16) != 0;
    }

    public static long _isFluid(long metadata) {
        return ((metadata >> (8 * 6 + 4)) & 1L);
    }

    public static boolean isBiomeColoured(long metadata) {
        return ((metadata >> (8 * 6)) & 1L) != 0;
    }

    public static long _isBiomeColoured(long metadata) {
        return ((metadata >> (8 * 6)) & 1L);
    }

    public static long _notIsBiomeColoured(long metadata) {
        return (((~metadata) >> (8 * 6)) & 1L);
    }

    //Cross-shaped ("render type 1") blocks: tall grass, flowers, saplings,
    //crops, reeds. They are not cubes - vanilla draws two diagonal planes - so
    //the mesher emits them as face 6/7 quads instead of a cube.
    public static boolean isCross(long metadata) {
        return ((metadata >> (8 * 6)) & 0x80) != 0;
    }

    public static long _isCross(long metadata) {
        return ((metadata >> (8 * 6 + 7)) & 1L);
    }

    public static boolean cullsSame(long metadata) {
        return ((metadata >> (8 * 6)) & 32) != 0;
    }

    public static boolean isFullyOpaque(long metadata) {
        return ((metadata >> (8 * 6)) & 64) != 0;
    }

    public static long _isFullyOpaque(long metadata) {
        return ((metadata >> (8 * 6 + 6)) & 1L);
    }

    //Light nibble lives in the high nibble of byte 7 (bits 60..63). Bit 55
    //(byte 6 bit 7) is the cross flag; the old shift (8*6+7 = bit 55) overlapped
    //it, so any emissive block with an odd light value (glowstone, lava, ...)
    //was misread as a cross plant.
    public static long lightEmission(long meta) {
        return (meta >> 60) & 0xFL;
    }
}