package com.cleanroommc.generator_accelerator.generator.storage;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.Chunk;

/**
 * Loaded vanilla chunks required by one generation step.
 */
public final class GenerationZoneCollection {
    public static final GenerationZoneCollection EMPTY = new GenerationZoneCollection(new Long2ObjectOpenHashMap<>(0));

    private final Long2ObjectOpenHashMap<Chunk> chunks;

    public GenerationZoneCollection(Long2ObjectOpenHashMap<Chunk> chunks) {
        this.chunks = chunks;
    }

    /**
     * Returns a loaded chunk from this step's zone. Chunk data is owned by the server thread.
     */
    public Chunk getChunk(int x, int z) {
        final Chunk chunk = chunks.get(ChunkPos.asLong(x, z));
        if (chunk == null) {
            throw new IllegalArgumentException("Chunk could not be found!");
        }

        return chunk;
    }

    public int size() {
        return this.chunks.size();
    }
}
