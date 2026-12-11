package com.cleanroommc.generator_accelerator.generator.storage;

import com.cleanroommc.generator_accelerator.api.generator.ModernChunkProviderInterface;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Loads or generates requested chunks on the owning world's server thread.
 */
public final class ModernChunkProvider implements ModernChunkProviderInterface {

    private static final int MAX_CHUNK_LOADS_PER_TICK = 4;

    private final Long2ObjectOpenHashMap<CompletableFuture<Chunk>> pendingChunks = new Long2ObjectOpenHashMap<>();

    private final LongLinkedOpenHashSet queuedCoordinates = new LongLinkedOpenHashSet();

    private final WorldServer world;

    private boolean stopped;

    public ModernChunkProvider(WorldServer world) {
        this.world = world;
    }

    @Override
    public Chunk getChunkIfLoaded(int x, int z) {
        this.checkServerThread();
        return this.world.getChunkProvider().getLoadedChunk(x, z);
    }

    @Override
    public CompletableFuture<Chunk> getChunkAsync(int x, int z) {
        long key = ChunkPos.asLong(x, z);
        CompletableFuture<Chunk> request;

        synchronized (this) {
            if (this.stopped) {
                return failedFuture(new IllegalStateException("Chunk provider is stopped"));
            }

            if (this.world.isCallingFromMinecraftThread()) {
                Chunk loadedChunk = this.world.getChunkProvider().getLoadedChunk(x, z);
                if (loadedChunk != null && (!this.world.chunkGenerator.isGenerating(x, z)
                    || loadedChunk.ga$isTerrainReady())) {
                    return CompletableFuture.completedFuture(loadedChunk);
                }
            }

            request = this.pendingChunks.get(key);
            if (request == null) {
                request = new CompletableFuture<>();
                this.pendingChunks.put(key, request);
                this.queuedCoordinates.add(key);
            }
        }

        return request;
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        return this.getChunkIfLoaded(x, z) != null;
    }

    @Override
    public void executeNext() {
        this.checkServerThread();
        for (int loadedCount = 0; loadedCount < MAX_CHUNK_LOADS_PER_TICK; loadedCount++) {
            long key;
            CompletableFuture<Chunk> request;
            synchronized (this) {
                if (this.stopped || this.queuedCoordinates.isEmpty()) {
                    return;
                }
                key = this.queuedCoordinates.removeFirstLong();
                request = this.pendingChunks.get(key);
            }
            if (request == null) {
                continue;
            }

            this.loadChunk(key, ChunkPos.getX(key), ChunkPos.getZ(key), request);
        }
    }

    @Override
    public void stop() {
        List<CompletableFuture<Chunk>> requests;
        synchronized (this) {
            if (this.stopped) {
                return;
            }
            this.stopped = true;
            requests = new ArrayList<>(this.pendingChunks.values());
            this.pendingChunks.clear();
            this.queuedCoordinates.clear();
        }

        IllegalStateException failure = new IllegalStateException("World unloaded during chunk loading");
        for (CompletableFuture<Chunk> request : requests) {
            request.completeExceptionally(failure);
        }
    }

    private void loadChunk(long key, int x, int z, CompletableFuture<Chunk> request) {
        synchronized (this) {
            if (this.stopped || this.pendingChunks.get(key) != request) {
                return;
            }
        }

        try {
            Chunk chunk = this.world.getChunkProvider().getLoadedChunk(x, z);
            if (chunk == null) {
                chunk = this.world.chunkGenerator.loadChunkForTerrain(x, z);
            }
            if (chunk == null) {
                throw new IllegalStateException("Chunk provider returned no chunk at " + x + ", " + z);
            }
            this.world.chunkGenerator.generateTerrain(chunk).whenComplete((terrainChunk, failure) -> {
                if (failure != null) {
                    this.failRequest(key, request, failure);
                } else {
                    this.completeRequest(key, request, terrainChunk);
                }
            });
        } catch (Throwable failure) {
            this.failRequest(key, request, failure);
        }
    }

    /** Fails a pending zone request when that chunk's GA pipeline fails. */
    public void failChunk(int x, int z, Throwable failure) {
        long key = ChunkPos.asLong(x, z);
        CompletableFuture<Chunk> request;
        synchronized (this) {
            request = this.pendingChunks.remove(key);
        }
        if (request != null) {
            request.completeExceptionally(failure);
        }
    }

    private void completeRequest(long key, CompletableFuture<Chunk> request, Chunk chunk) {
        synchronized (this) {
            if (this.pendingChunks.remove(key) != request) {
                return;
            }
        }
        request.complete(chunk);
    }

    private void failRequest(long key, CompletableFuture<Chunk> request, Throwable failure) {
        synchronized (this) {
            if (this.pendingChunks.remove(key) != request) {
                return;
            }
        }
        request.completeExceptionally(failure);
    }

    private void checkServerThread() {
        if (!this.world.isCallingFromMinecraftThread()) {
            throw new IllegalStateException("Loaded chunks must be queried from the server thread");
        }
    }

    private static <T> CompletableFuture<T> failedFuture(Throwable failure) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(failure);
        return future;
    }
}
