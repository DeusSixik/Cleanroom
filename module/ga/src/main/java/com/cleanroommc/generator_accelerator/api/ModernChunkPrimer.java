package com.cleanroommc.generator_accelerator.api;

public interface ModernChunkPrimer {

    static int ga$getDataSize(int height) {
        return Math.multiplyExact(16 * 16, height);
    }

    int ga$getBlockIndex(int x, int y, int z);
}
