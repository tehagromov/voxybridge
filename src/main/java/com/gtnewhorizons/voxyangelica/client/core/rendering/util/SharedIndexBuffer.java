package com.gtnewhorizons.voxyangelica.client.core.rendering.util;

import com.gtnewhorizons.voxyangelica.client.core.gl.GlBuffer;
import com.gtnewhorizons.voxyangelica.common.util.MemoryBuffer;
import com.gtnewhorizons.voxyangelica.common.util.UnsafeUtil;

//Has a base index buffer of 16380 quads, and also a 1 cube byte index buffer at the end
public class SharedIndexBuffer {
    public static final int CUBE_INDEX_OFFSET = (1 << 16) * 6 * 2;
    public static final SharedIndexBuffer INSTANCE = new SharedIndexBuffer();
    public static final SharedIndexBuffer INSTANCE_BYTE = new SharedIndexBuffer(true);
    public static final SharedIndexBuffer INSTANCE_BB_BYTE = new SharedIndexBuffer(true, true);

    private final GlBuffer indexBuffer;

    public SharedIndexBuffer() {
        this.indexBuffer = new GlBuffer((1 << 16) * 6 * 2 + 6 * 2 * 3);
        MemoryBuffer quadIndexBuff = generateQuadIndicesShort(16380);
        MemoryBuffer cubeBuff = generateCubeIndexBuffer();

        long ptr = UploadStream.INSTANCE.upload(this.indexBuffer, 0, this.indexBuffer.size());
        quadIndexBuff.cpyTo(ptr);
        cubeBuff.cpyTo((1 << 16) * 2 * 6 + ptr);

        quadIndexBuff.free();
        cubeBuff.free();
        UploadStream.INSTANCE.commit();
    }

    private SharedIndexBuffer(boolean type2) {
        this.indexBuffer = new GlBuffer((1 << 8) * 6 + 6 * 2 * 3);
        MemoryBuffer quadIndexBuff = generateQuadIndicesByte(63);
        MemoryBuffer cubeBuff = generateCubeIndexBuffer();

        long ptr = UploadStream.INSTANCE.upload(this.indexBuffer, 0, this.indexBuffer.size());
        quadIndexBuff.cpyTo(ptr);
        cubeBuff.cpyTo((1 << 8) * 6 + ptr);

        quadIndexBuff.free();
        cubeBuff.free();
        UploadStream.INSTANCE.commit();
    }

    private SharedIndexBuffer(boolean type2, boolean type3) {
        this.indexBuffer = new GlBuffer(6 * 2 * 3 * (256 / 8));
        MemoryBuffer cubeBuff = generateByteCubesIndexBuffer(256 / 8);

        cubeBuff.cpyTo(UploadStream.INSTANCE.upload(this.indexBuffer, 0, this.indexBuffer.size()));
        UploadStream.INSTANCE.commit();
        cubeBuff.free();
    }

    private static MemoryBuffer generateCubeIndexBuffer() {
        MemoryBuffer buffer = new MemoryBuffer(6 * 2 * 3);
        long ptr = buffer.address;
        UnsafeUtil.memSet(ptr, 6 * 2 * 3L, (byte) 0);

        //Bottom face
        UnsafeUtil.memPutByte(ptr++, (byte) 0);
        UnsafeUtil.memPutByte(ptr++, (byte) 1);
        UnsafeUtil.memPutByte(ptr++, (byte) 2);
        UnsafeUtil.memPutByte(ptr++, (byte) 3);
        UnsafeUtil.memPutByte(ptr++, (byte) 2);
        UnsafeUtil.memPutByte(ptr++, (byte) 1);

        //top face
        UnsafeUtil.memPutByte(ptr++, (byte) 6);
        UnsafeUtil.memPutByte(ptr++, (byte) 5);
        UnsafeUtil.memPutByte(ptr++, (byte) 4);
        UnsafeUtil.memPutByte(ptr++, (byte) 5);
        UnsafeUtil.memPutByte(ptr++, (byte) 6);
        UnsafeUtil.memPutByte(ptr++, (byte) 7);

        //north face
        UnsafeUtil.memPutByte(ptr++, (byte) 0);
        UnsafeUtil.memPutByte(ptr++, (byte) 4);
        UnsafeUtil.memPutByte(ptr++, (byte) 1);
        UnsafeUtil.memPutByte(ptr++, (byte) 5);
        UnsafeUtil.memPutByte(ptr++, (byte) 1);
        UnsafeUtil.memPutByte(ptr++, (byte) 4);

        //south face
        UnsafeUtil.memPutByte(ptr++, (byte) 3);
        UnsafeUtil.memPutByte(ptr++, (byte) 6);
        UnsafeUtil.memPutByte(ptr++, (byte) 2);
        UnsafeUtil.memPutByte(ptr++, (byte) 6);
        UnsafeUtil.memPutByte(ptr++, (byte) 3);
        UnsafeUtil.memPutByte(ptr++, (byte) 7);

        //west face
        UnsafeUtil.memPutByte(ptr++, (byte) 2);
        UnsafeUtil.memPutByte(ptr++, (byte) 4);
        UnsafeUtil.memPutByte(ptr++, (byte) 0);
        UnsafeUtil.memPutByte(ptr++, (byte) 4);
        UnsafeUtil.memPutByte(ptr++, (byte) 2);
        UnsafeUtil.memPutByte(ptr++, (byte) 6);

        //east face
        UnsafeUtil.memPutByte(ptr++, (byte) 1);
        UnsafeUtil.memPutByte(ptr++, (byte) 5);
        UnsafeUtil.memPutByte(ptr++, (byte) 3);
        UnsafeUtil.memPutByte(ptr++, (byte) 7);
        UnsafeUtil.memPutByte(ptr++, (byte) 3);
        UnsafeUtil.memPutByte(ptr++, (byte) 5);

        return buffer;
    }

    private static MemoryBuffer generateByteCubesIndexBuffer(int cnt) {
        MemoryBuffer buffer = new MemoryBuffer((long) cnt * 6 * 2 * 3);
        long ptr = buffer.address;
        UnsafeUtil.memSet(ptr, buffer.size, (byte) 0);

        for (int i = 0; i < cnt; i++) {
            int j = i * 8;

            //Bottom face
            UnsafeUtil.memPutByte(ptr++, (byte) (0 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (1 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (2 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (3 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (2 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (1 + j));

            //top face
            UnsafeUtil.memPutByte(ptr++, (byte) (6 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (5 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (4 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (5 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (6 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (7 + j));

            //north face
            UnsafeUtil.memPutByte(ptr++, (byte) (0 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (4 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (1 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (5 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (1 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (4 + j));

            //south face
            UnsafeUtil.memPutByte(ptr++, (byte) (3 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (6 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (2 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (6 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (3 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (7 + j));

            //west face
            UnsafeUtil.memPutByte(ptr++, (byte) (2 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (4 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (0 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (4 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (2 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (6 + j));

            //east face
            UnsafeUtil.memPutByte(ptr++, (byte) (1 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (5 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (3 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (7 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (3 + j));
            UnsafeUtil.memPutByte(ptr++, (byte) (5 + j));
        }

        return buffer;
    }

    public static MemoryBuffer generateQuadIndicesByte(int quadCount) {
        if ((quadCount * 4) >= 1 << 8) {
            throw new IllegalArgumentException("Quad count to large");
        }
        MemoryBuffer buffer = new MemoryBuffer(quadCount * 6L);
        long ptr = buffer.address;
        for (int i = 0; i < quadCount * 4; i += 4) {
            UnsafeUtil.memPutByte(ptr + (0), (byte) (i + 1));
            UnsafeUtil.memPutByte(ptr + (1), (byte) (i + 2));
            UnsafeUtil.memPutByte(ptr + (2), (byte) (i + 0));
            UnsafeUtil.memPutByte(ptr + (3), (byte) (i + 1));
            UnsafeUtil.memPutByte(ptr + (4), (byte) (i + 3));
            UnsafeUtil.memPutByte(ptr + (5), (byte) (i + 2));

            ptr += 6;
        }

        return buffer;
    }
    public static MemoryBuffer generateQuadIndicesShort(int quadCount) {
        if ((quadCount * 4) >= 1 << 16) {
            throw new IllegalArgumentException("Quad count to large");
        }
        MemoryBuffer buffer = new MemoryBuffer(quadCount * 6L * 2);
        long ptr = buffer.address;
        for (int i = 0; i < quadCount * 4; i += 4) {
            UnsafeUtil.memPutShort(ptr + (0 * 2), (short) (i + 1));
            UnsafeUtil.memPutShort(ptr + (1 * 2), (short) (i + 2));
            UnsafeUtil.memPutShort(ptr + (2 * 2), (short) (i + 0));
            UnsafeUtil.memPutShort(ptr + (3 * 2), (short) (i + 1));
            UnsafeUtil.memPutShort(ptr + (4 * 2), (short) (i + 3));
            UnsafeUtil.memPutShort(ptr + (5 * 2), (short) (i + 2));

            ptr += 6 * 2;
        }

        return buffer;
    }

    public static MemoryBuffer generateQuadIndicesInt(int quadCount) {
        MemoryBuffer buffer = new MemoryBuffer(quadCount * 6L * 2);
        long ptr = buffer.address;
        for (int i = 0; i < quadCount * 4; i += 4) {
            UnsafeUtil.memPutInt(ptr + (0 * 4), i);
            UnsafeUtil.memPutInt(ptr + (1 * 4), (i + 1));
            UnsafeUtil.memPutInt(ptr + (2 * 4), (i + 2));
            UnsafeUtil.memPutInt(ptr + (3 * 4), (i + 1));
            UnsafeUtil.memPutInt(ptr + (4 * 4), (i + 3));
            UnsafeUtil.memPutInt(ptr + (5 * 4), (i + 2));
            ptr += 6 * 4;
        }
        return buffer;
    }

    public int id() {
        return this.indexBuffer.id;
    }
}