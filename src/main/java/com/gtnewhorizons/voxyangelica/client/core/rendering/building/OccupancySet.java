package com.gtnewhorizons.voxyangelica.client.core.rendering.building;

import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;

import java.util.Arrays;

//Port of me.cortex.voxy.client.core.rendering.building.OccupancySet.
//Integer.compress is emulated (Java 8 target, reference uses Java 19+).
public class OccupancySet {
    //2-level compacted bitset: top = 4x4x4 occupancy, bottom = 8 longs per occupied top cell.
    //Compresses a 32x32x32 boolean grid with exactly 1 field per populated macro-cell.

    private long topLvl;//4x4x4
    private final long[] bottomLvl = new long[(4 * 4 * 4) * 8];

    //PEXT: gather bits of `pos` at positions given by `msk` into the low bits.
    private static int compress(int val, int msk) {
        int res = 0;
        int outBit = 0;
        while (msk != 0) {
            int bit = Integer.numberOfTrailingZeros(msk);
            msk &= msk - 1;
            if (((val >>> bit) & 1) != 0) {
                res |= 1 << outBit;
            }
            outBit++;
        }
        return res;
    }

    public void set(final int pos) {
        final long topBit = 1L << compress(pos, 0b11000_11000_11000);
        final int botIdx = compress(pos, 0b00111_00111_00111);

        int baseBotIdx = Long.bitCount(this.topLvl & (topBit - 1)) * 8;
        if ((this.topLvl & topBit) == 0) {
            long toMove = this.topLvl & (~((topBit << 1) - 1));
            if (toMove != 0) {
                int base = baseBotIdx + 8;
                int count = Long.bitCount(toMove);
                for (int i = base + count * 8 - 1; base <= i; i--) {
                    this.bottomLvl[i] = this.bottomLvl[i - 8];
                }
                for (int i = baseBotIdx; i < baseBotIdx + 8; i++) {
                    this.bottomLvl[i] = 0;
                }
            }

            this.topLvl |= topBit;
        }

        this.bottomLvl[baseBotIdx + (botIdx >> 6)] |= 1L << (botIdx & 63);
    }

    private boolean get(int pos) {
        final long topBit = 1L << compress(pos, 0b11000_11000_11000);
        final int botIdx = compress(pos, 0b00111_00111_00111);
        if ((this.topLvl & topBit) == 0) {
            return false;
        }
        int baseBotIdx = Long.bitCount(this.topLvl & (topBit - 1)) * 8;

        return (this.bottomLvl[baseBotIdx + (botIdx >> 6)] & (1L << (botIdx & 63))) != 0;
    }

    public void reset() {
        if (this.topLvl != 0) {
            Arrays.fill(this.bottomLvl, 0);
        }
        this.topLvl = 0;
    }

    public int writeSize() {
        return 8 + Long.bitCount(this.topLvl) * 8 * 8;
    }

    public boolean isEmpty() {
        return this.topLvl == 0;
    }

    public void write(long ptr, boolean asLongs) {
        if (asLongs) {
            UnsafeUtil.memPutLong(ptr, this.topLvl);
            ptr += 8;
            int cnt = Long.bitCount(this.topLvl);
            for (int i = 0; i < cnt; i++) {
                for (int j = 0; j < 8; j++) {
                    UnsafeUtil.memPutLong(ptr, this.bottomLvl[i * 8 + j]);
                    ptr += 8;
                }
            }
        } else {
            UnsafeUtil.memPutInt(ptr, (int) (this.topLvl >>> 32));
            ptr += 4;
            UnsafeUtil.memPutInt(ptr, (int) this.topLvl);
            ptr += 4;
            int cnt = Long.bitCount(this.topLvl);
            for (int i = 0; i < cnt; i++) {
                for (int j = 0; j < 8; j++) {
                    long v = this.bottomLvl[i * 8 + j];
                    UnsafeUtil.memPutInt(ptr, (int) (v >>> 32));
                    ptr += 4;
                    UnsafeUtil.memPutInt(ptr, (int) v);
                    ptr += 4;
                }
            }
        }
    }
}