package com.cleanroommc.generator_accelerator.api.generator;

import net.minecraft.world.chunk.Chunk;

import java.util.concurrent.CompletableFuture;

public interface ChunkGeneratorInterface {

    CompletableFuture<GenerationChunkInterface> generate(Chunk chunk);
}
