package com.cleanroommc.generator_accelerator.generator;

import com.cleanroommc.generator_accelerator.api.generator.ModernChunkProviderInterface;
import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;
import com.cleanroommc.generator_accelerator.api.generator.step.ZoneCollector;
import com.cleanroommc.generator_accelerator.generator.storage.GenerationZoneCollection;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Collects a step's required chunks after loading or generating each coordinate. */
public final class ChunkGenerationZoneCollector implements ZoneCollector {

    private final ModernChunkProviderInterface chunkProvider;

    public ChunkGenerationZoneCollector(ModernChunkProviderInterface chunkProvider) {
        this.chunkProvider = chunkProvider;
    }

    @Override
    public CompletableFuture<GenerationZoneCollection> collect(ChunkGenerationStep step, int chunkX, int chunkZ) {
        if (step.zoneType() == null) {
            return CompletableFuture.completedFuture(GenerationZoneCollection.EMPTY);
        }

        long[] positions = step.zoneType().collectPositions(step.radius(), chunkX, chunkZ);
        List<CompletableFuture<Chunk>> chunkRequests = new ArrayList<>(positions.length);
        for (long position : positions) {
            chunkRequests.add(this.chunkProvider.getChunkAsync(ChunkPos.getX(position), ChunkPos.getZ(position)));
        }

        CompletableFuture<?>[] requests = chunkRequests.toArray(new CompletableFuture<?>[0]);
        return CompletableFuture.allOf(requests).thenApply(ignored -> {
            Long2ObjectOpenHashMap<Chunk> chunks = new Long2ObjectOpenHashMap<>(positions.length);
            for (int index = 0; index < positions.length; index++) {
                chunks.put(positions[index], chunkRequests.get(index).join());
            }
            return new GenerationZoneCollection(chunks);
        });
    }
}
