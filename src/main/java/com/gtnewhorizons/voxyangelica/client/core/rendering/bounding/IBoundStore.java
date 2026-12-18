package com.gtnewhorizons.voxyangelica.client.core.rendering.bounding;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.client.core.rendering.Viewport;
import com.gtnewhorizons.voxyangelica.commonImpl.VoxyCommon;

public interface IBoundStore {
    GlBuffer getBuffer();
    int getCount();

    default void preRender(Viewport<?> viewport) {};
    default void postRender(Viewport<?> viewport) {};

    void free();

    //1.7.10 stand-in for the vanilla render distance used by the bound stores/renderer.
    //The integration layer updates this from the in-game setting.
    final class RenderDistanceHolder {
        static float VALUE = 10 * 16;//In blocks
    }

    static float getRenderDistanceBlocks() {
        return RenderDistanceHolder.VALUE;
    }

    static void setRenderDistanceBlocks(float renderDistanceBlocks) {
        RenderDistanceHolder.VALUE = renderDistanceBlocks;
    }

    //Chunk-section position helpers, stand-in for net.minecraft.core.SectionPos
    //(y: bits 0-19, x: bits 20-41, z: bits 42-63).
    static long asSectionPos(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 20) | ((long) (y & 0xFFFFF)) | ((long) (z & 0x3FFFFF) << 42);
    }

    static int sectionPosX(long pos) {
        return (int) (pos >> 20);
    }

    static int sectionPosY(long pos) {
        return (int) (pos << 44 >> 44);
    }

    static int sectionPosZ(long pos) {
        return (int) (pos >> 42);
    }

    static long transformBeforeStore(long pos) {
        //Do some very cheeky stuff for MiB
        if (VoxyCommon.IS_MINE_IN_ABYSS) {
            int x = sectionPosX(pos);
            int y = sectionPosY(pos);
            int sector = (x+512)>>10;
            x-=sector<<10;
            y+=16+(256-32-sector*30);

            return asSectionPos(x, y, sectionPosZ(pos));
        } else {
            return pos;
        }
    }
}