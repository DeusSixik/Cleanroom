package com.cleanroommc.generator_accelerator.api.generator.step;

import com.cleanroommc.generator_accelerator.generator.storage.GenerationZoneCollection;

import java.util.concurrent.CompletableFuture;

public interface ZoneCollector {

    CompletableFuture<GenerationZoneCollection> collect(ChunkGenerationStep step, int chunkX, int chunkZ);
}
