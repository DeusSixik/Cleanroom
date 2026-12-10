/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package net.minecraft.world.gen;

import net.minecraft.init.Bootstrap;
import net.minecraft.world.chunk.ChunkPrimer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Regression checks for the flattened Overworld density grid. */
class ChunkGeneratorOverworldTest {

    /** Initializes Minecraft's block registry before loading the chunk generator class. */
    @BeforeAll
    static void initializeMinecraftRegistries() {
        Bootstrap.register();
    }

    /** Ensures the vanilla-height density grid contains all 25 columns and 33 Y samples. */
    @Test
    void calculateHeightMapSize_vanillaHeight_allocatesAllDensitySamples() {
        assertEquals(825, ChunkGeneratorOverworld.calculateHeightMapSize(33));
    }

    /** Ensures a 512-block world has room for all 25 columns and 65 Y samples. */
    @Test
    void calculateHeightMapSize_height512_allocatesAllDensitySamples() {
        int heightMapSize = ChunkGeneratorOverworld.calculateHeightMapSize(65);
        int finalColumnStart = (4 * 5 + 4) * 65;

        assertEquals(1625, heightMapSize);
        assertEquals(1624, finalColumnStart + 64);
        assertEquals(heightMapSize - 1, finalColumnStart + 64);
    }

    /** Checks that a 512-block primer accepts Y=511 and rejects the exclusive top bound Y=512. */
    @Test
    void chunkPrimer_height512_lastValidY_isHeightMinusOne() {
        ChunkPrimer primer = new ChunkPrimer(512);

        assertEquals(131071, primer.ga$getBlockIndex(15, 511, 15));
        assertThrows(IndexOutOfBoundsException.class, () -> primer.ga$getBlockIndex(15, 512, 15));
    }
}
