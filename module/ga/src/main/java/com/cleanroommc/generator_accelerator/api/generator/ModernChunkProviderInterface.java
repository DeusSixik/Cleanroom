package com.cleanroommc.generator_accelerator.api.generator;

import java.util.concurrent.CompletableFuture;
import net.minecraft.world.chunk.Chunk;

public interface ModernChunkProviderInterface {

    Chunk getChunkIfLoaded(int x, int z);

    CompletableFuture<Chunk> getChunkAsync(int x, int z);

    boolean isChunkLoaded(int x, int z);

    void executeNext();

    void stop();
}
