package com.cleanroommc.generator_accelerator.generator;

import com.cleanroommc.generator_accelerator.api.generator.ChunkGeneratorInterface;
import com.cleanroommc.generator_accelerator.api.generator.GenerationChunkInterface;
import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;
import com.cleanroommc.generator_accelerator.generator.chunk.GenerationChunk;
import com.cleanroommc.generator_accelerator.generator.storage.GenerationZoneCollection;
import com.cleanroommc.generator_accelerator.generator.storage.ModernChunkProvider;
import com.cleanroommc.generator_accelerator.generator.step.GenerationStepRegister;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Schedules bounded asynchronous chunk-generation work for one server world.
 */
public final class BaseChunkGenerator implements ChunkGeneratorInterface {

    /**
     * Number of generation workers owned by each world.
     */
    private static final int WORKER_COUNT = 4;

    /**
     * Maximum number of queued generation tasks in addition to running workers.
     */
    private static final int TASK_QUEUE_CAPACITY = 64;

    /**
     * Maximum number of chunks that may hold a full-height primer at once.
     */
    private static final int ACTIVE_CHUNK_CAPACITY = WORKER_COUNT + TASK_QUEUE_CAPACITY;

    /**
     * Logger for failures that cause a chunk request to be discarded.
     */
    private static final Logger LOGGER = LogManager.getLogger();

    /**
     * Queued chunk coordinates in request order, packed with {@link ChunkPos#asLong(int, int)}.
     */
    private final LongLinkedOpenHashSet pendingCoordinates = new LongLinkedOpenHashSet();

    /**
     * Futures for queued and active requests, indexed by packed chunk coordinates.
     */
    private final Long2ObjectOpenHashMap<CompletableFuture<GenerationChunkInterface>> pendingRequests =
        new Long2ObjectOpenHashMap<>();

    /**
     * Loaded Minecraft chunks that will receive the generated section data.
     */
    private final Long2ObjectOpenHashMap<Chunk> pendingTargetChunks = new Long2ObjectOpenHashMap<>();

    /** Futures completed as soon as a chunk's terrain and biome surface are installed. */
    private final Long2ObjectOpenHashMap<CompletableFuture<Chunk>> pendingTerrainRequests = new Long2ObjectOpenHashMap<>();

    /** Requests that must continue from terrain installation through population and lighting. */
    private final LongOpenHashSet fullGenerationRequests = new LongOpenHashSet();

    /** Coordinates whose existing terrain is installed and need to resume at population. */
    private final LongOpenHashSet resumeAfterTerrain = new LongOpenHashSet();

    /** Chunk requests currently occupying terrain-generation capacity. */
    private final LongOpenHashSet terrainGenerationRequests = new LongOpenHashSet();

    /** Coordinates being created by neighborhood requests, which need terrain only. */
    private final ThreadLocal<LongOpenHashSet> terrainOnlyLoads =
        ThreadLocal.withInitial(LongOpenHashSet::new);

    /**
     * Generation state retained for admitted requests, including chunks waiting for neighboring terrain.
     */
    private final ArrayDeque<GenerationChunk> activeChunks = new ArrayDeque<>(ACTIVE_CHUNK_CAPACITY);

    /**
     * World whose chunk map receives completed chunks.
     */
    private final WorldServer world;

    /**
     * Bounded executor shared by chunk generation steps in this world.
     */
    private final ThreadPoolExecutor executorService;

    /**
     * Provider that loads zone chunks on the server thread.
     */
    private final ModernChunkProvider chunkProvider;

    /**
     * Collects the chunks requested by each generation step.
     */
    private final ChunkGenerationZoneCollector zoneCollector;

    /**
     * Schedules world and chunk access on this world's server thread.
     */
    private final Executor mainThreadExecutor;

    /**
     * Indicates that the world has unloaded and this generator has stopped accepting work.
     */
    private boolean stopped;

    /**
     * Creates a generator with a fixed number of workers and a bounded task queue.
     *
     * @param world server world that owns this generator.
     */
    public BaseChunkGenerator(WorldServer world) {
        GenerationStepRegister.lock();
        this.world = world;
        this.chunkProvider = new ModernChunkProvider(world);
        this.zoneCollector = new ChunkGenerationZoneCollector(this.chunkProvider);
        this.mainThreadExecutor = command -> this.world.addScheduledTask(command);
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "GA-Chunk-Generator-" + world.provider.getDimension());
            thread.setDaemon(true);
            return thread;
        };
        this.executorService = new ThreadPoolExecutor(
            WORKER_COUNT,
            WORKER_COUNT,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(TASK_QUEUE_CAPACITY),
            threadFactory,
            new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Queues a chunk request without allocating its large primer until worker capacity is available.
     * Repeated requests for the same coordinate share one future and one generation operation.
     *
     * @param chunkX chunk X coordinate.
     * @param chunkZ chunk Z coordinate.
     * @return future completed when the generated chunk is installed, or failed if generation fails.
     */
    @Override
    public synchronized CompletableFuture<GenerationChunkInterface> generate(Chunk targetChunk) {
        if (this.isTerrainOnlyLoad(targetChunk)) {
            return CompletableFuture.completedFuture(
                new GenerationChunk(targetChunk, targetChunk.x, targetChunk.z));
        }

        if (stopped) {
            return failedFuture(new IllegalStateException("Chunk generator is stopped"));
        }

        int chunkX = targetChunk.x;
        int chunkZ = targetChunk.z;
        long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
        if (targetChunk.ga$isTerrainReady() && targetChunk.isTerrainPopulated()) {
            return CompletableFuture.completedFuture(
                new GenerationChunk(targetChunk, GenerationStepRegister.FULL, chunkX, chunkZ, null));
        }

        CompletableFuture<GenerationChunkInterface> existingRequest = this.pendingRequests.get(chunkKey);
        if (existingRequest != null) {
            this.fullGenerationRequests.add(chunkKey);
            return existingRequest;
        }

        CompletableFuture<GenerationChunkInterface> request = new CompletableFuture<>();
        this.pendingRequests.put(chunkKey, request);
        CompletableFuture<Chunk> terrainRequest = new CompletableFuture<>();
        this.pendingTerrainRequests.put(chunkKey, terrainRequest);
        this.pendingTargetChunks.put(chunkKey, targetChunk);
        this.fullGenerationRequests.add(chunkKey);
        if (targetChunk.ga$isTerrainReady()) {
            this.resumeAfterTerrain.add(chunkKey);
            terrainRequest.complete(targetChunk);
        }
        this.pendingCoordinates.add(chunkKey);
        return request;
    }

    /** Loads a chunk requested by a generation step without starting its full population pipeline. */
    public Chunk loadChunkForTerrain(int chunkX, int chunkZ) {
        long chunkKey = ChunkPos.asLong(chunkX, chunkZ);
        LongOpenHashSet loadingCoordinates = this.terrainOnlyLoads.get();
        boolean added = loadingCoordinates.add(chunkKey);
        try {
            return this.world.getChunkProvider().provideChunk(chunkX, chunkZ);
        } finally {
            if (added) {
                loadingCoordinates.remove(chunkKey);
            }
            if (loadingCoordinates.isEmpty()) {
                this.terrainOnlyLoads.remove();
            }
        }
    }

    private boolean isTerrainOnlyLoad(Chunk chunk) {
        LongOpenHashSet loadingCoordinates = this.terrainOnlyLoads.get();
        boolean terrainOnly = loadingCoordinates.contains(ChunkPos.asLong(chunk.x, chunk.z));
        if (loadingCoordinates.isEmpty()) {
            this.terrainOnlyLoads.remove();
        }
        return terrainOnly;
    }

    /** Queues only terrain and biome surface generation for a chunk needed by a neighboring step. */
    public synchronized CompletableFuture<Chunk> generateTerrain(Chunk targetChunk) {
        if (this.stopped) {
            return failedFuture(new IllegalStateException("Chunk generator is stopped"));
        }

        if (targetChunk.ga$isTerrainReady()) {
            return CompletableFuture.completedFuture(targetChunk);
        }

        long chunkKey = ChunkPos.asLong(targetChunk.x, targetChunk.z);
        CompletableFuture<Chunk> terrainRequest = this.pendingTerrainRequests.get(chunkKey);
        if (terrainRequest != null) {
            return terrainRequest;
        }

        CompletableFuture<GenerationChunkInterface> generationRequest = new CompletableFuture<>();
        terrainRequest = new CompletableFuture<>();
        this.pendingRequests.put(chunkKey, generationRequest);
        this.pendingTerrainRequests.put(chunkKey, terrainRequest);
        this.pendingTargetChunks.put(chunkKey, targetChunk);
        this.pendingCoordinates.add(chunkKey);
        return terrainRequest;
    }

    /** Completes terrain generation while the server initializes the initial world spawn. */
    public Chunk generateTerrainBlocking(Chunk targetChunk) {
        if (!this.world.isCallingFromMinecraftThread()) {
            throw new IllegalStateException("Blocking terrain generation is only allowed on the server thread");
        }

        this.generate(targetChunk);
        CompletableFuture<Chunk> request = this.generateTerrain(targetChunk);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!request.isDone()) {
            this.executeNext();
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("Timed out generating spawn terrain at " + targetChunk.x + ", " + targetChunk.z);
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        return request.join();
    }

    /**
     * Advances completed tasks and admits queued requests while primer capacity is available.
     */
    public synchronized void executeNext() {
        if (this.stopped) {
            return;
        }

        this.chunkProvider.executeNext();
        this.advanceActiveChunks();
        this.admitPendingChunks();
    }

    /**
     * Returns whether a chunk's generation request is still waiting to be installed.
     */
    public synchronized boolean isGenerating(int chunkX, int chunkZ) {
        return this.pendingRequests.containsKey(ChunkPos.asLong(chunkX, chunkZ));
    }

    /**
     * Stops this generator and fails requests that cannot finish after shutdown.
     */
    public synchronized void stop() {
        if (this.stopped) {
            return;
        }
        this.stopped = true;
        this.executorService.shutdownNow();
        this.chunkProvider.stop();

        IllegalStateException failure = new IllegalStateException("World unloaded during chunk generation");
        for (CompletableFuture<GenerationChunkInterface> request : this.pendingRequests.values()) {
            request.completeExceptionally(failure);
        }
        this.pendingRequests.clear();
        this.pendingTargetChunks.clear();
        for (CompletableFuture<Chunk> request : this.pendingTerrainRequests.values()) {
            request.completeExceptionally(failure);
        }
        this.pendingTerrainRequests.clear();
        this.fullGenerationRequests.clear();
        this.resumeAfterTerrain.clear();
        this.terrainGenerationRequests.clear();
        this.pendingCoordinates.clear();

        for (GenerationChunk chunk : this.activeChunks) {
            if (chunk.takeOwner()) {
                try {
                    chunk.discard();
                } finally {
                    chunk.releaseOwner();
                }
            }
        }
        this.activeChunks.clear();
    }

    /**
     * Processes finished chunk stages and moves each chunk to its next registered stage.
     */
    private void advanceActiveChunks() {
        Iterator<GenerationChunk> iterator = this.activeChunks.iterator();
        while (iterator.hasNext()) {
            GenerationChunk chunk = iterator.next();
            long chunkKey = ChunkPos.asLong(chunk.getX(), chunk.getZ());
            if (!this.pendingRequests.containsKey(chunkKey)) {
                if (chunk.isComplete()) {
                    this.discardActiveChunk(iterator, chunk);
                }
                continue;
            }
            if (!chunk.isComplete()) {
                continue;
            }

            CompletableFuture<GenerationChunkInterface> currentTask = chunk.currentTask();
            if (currentTask == null) {
                this.failChunk(iterator, chunk, new IllegalStateException("Chunk completed without a task"));
                continue;
            }
            if (currentTask.isCompletedExceptionally() || currentTask.isCancelled()) {
                Throwable failure = taskFailure(currentTask);
                this.failChunk(iterator, chunk, failure);
                continue;
            }

            if (chunk.step() == GenerationStepRegister.INSTALL) {
                this.terrainGenerationRequests.remove(chunkKey);
                this.completeTerrainRequest(chunk);
                if (!this.fullGenerationRequests.contains(chunkKey)) {
                    this.finishTerrainOnly(iterator, chunk, chunkKey);
                    continue;
                }
            }

            ChunkGenerationStep nextStep = GenerationStepRegister.nextStep(chunk.step());
            if (nextStep == null) {
                this.finishChunk(iterator, chunk);
            } else if (this.hasTaskCapacity()) {
                Throwable failure = this.scheduleStep(chunk, nextStep);
                if (failure != null) {
                    this.failChunk(iterator, chunk, failure);
                }
            }
        }
    }

    /**
     * Admits requests while terrain generation and executor capacity are available.
     */
    private void admitPendingChunks() {
        while (!this.pendingCoordinates.isEmpty() && this.hasTerrainCapacity()) {
            long chunkKey = this.pendingCoordinates.firstLong();
            if (!this.pendingRequests.containsKey(chunkKey)) {
                this.pendingCoordinates.removeFirstLong();
                continue;
            }
            boolean resumeAfterTerrain = this.resumeAfterTerrain.contains(chunkKey);
            if (!resumeAfterTerrain && !this.hasTaskCapacity()) {
                return;
            }

            this.pendingCoordinates.removeFirstLong();
            int chunkX = ChunkPos.getX(chunkKey);
            int chunkZ = ChunkPos.getZ(chunkKey);
            Chunk targetChunk = this.pendingTargetChunks.remove(chunkKey);
            if (targetChunk == null) {
                this.failPendingRequest(chunkKey,
                    new IllegalStateException("Pending chunk request has no target chunk"));
                continue;
            }

            this.resumeAfterTerrain.remove(chunkKey);
            GenerationChunk chunk = new GenerationChunk(targetChunk, chunkX, chunkZ);
            this.activeChunks.addLast(chunk);

            try {
                if (resumeAfterTerrain) {
                    if (!chunk.takeOwner()) {
                        throw new IllegalStateException("New generation chunk is already owned");
                    }
                    try {
                        chunk.updateStep(GenerationStepRegister.INSTALL);
                        chunk.setGeneratedChunk(targetChunk);
                        chunk.setTask(CompletableFuture.completedFuture(chunk));
                    } finally {
                        chunk.releaseOwner();
                    }
                } else {
                    GenerationStepRegister.EMPTY.task().runInternal(null, chunk, null, this.executorService, null);
                }
            } catch (Throwable failure) {
                this.failActiveChunk(chunk, failure);
                continue;
            }

            if (resumeAfterTerrain) {
                continue;
            }

            this.terrainGenerationRequests.add(chunkKey);
            if (this.hasTaskCapacity()) {
                ChunkGenerationStep firstStep = GenerationStepRegister.nextStep(GenerationStepRegister.EMPTY);
                if (firstStep != null) {
                    Throwable failure = this.scheduleStep(chunk, firstStep);
                    if (failure != null) {
                        this.failActiveChunk(chunk, failure);
                    }
                }
            }
        }
    }

    /**
     * Starts one generation step without advancing state when the executor rejects submission.
     */
    private Throwable scheduleStep(GenerationChunk chunk, ChunkGenerationStep step) {
        if (!chunk.takeOwner()) {
            return new IllegalStateException("Chunk is already owned while advancing generation");
        }
        CompletableFuture<GenerationChunkInterface> stageCompletion = new CompletableFuture<>();
        try {
            chunk.updateStep(step);
            chunk.setTask(stageCompletion);
        } finally {
            chunk.releaseOwner();
        }

        CompletableFuture<GenerationZoneCollection> collectionFuture;
        try {
            collectionFuture = this.zoneCollector.collect(step, chunk.getX(), chunk.getZ());
        } catch (Throwable failure) {
            stageCompletion.completeExceptionally(failure);
            return null;
        }

        collectionFuture.whenComplete((collection, collectionFailure) -> {
            if (collectionFailure != null) {
                stageCompletion.completeExceptionally(unwrapFailure(collectionFailure));
                return;
            }

            try {
                CompletableFuture<GenerationChunkInterface> task = step.task().runInternal(
                    null, chunk, collection, this.executorService, this.mainThreadExecutor);
                task.whenComplete((result, taskFailure) -> {
                    if (taskFailure != null) {
                        stageCompletion.completeExceptionally(unwrapFailure(taskFailure));
                    } else {
                        stageCompletion.complete(result);
                    }
                });
            } catch (Throwable failure) {
                stageCompletion.completeExceptionally(failure);
            }
        });
        return null;
    }

    /**
     * Checks both running workers and queued tasks before starting another asynchronous stage.
     */
    private boolean hasTaskCapacity() {
        return this.executorService.getActiveCount() + this.executorService.getQueue().size()
            < WORKER_COUNT + TASK_QUEUE_CAPACITY;
    }

    /** Limits retained terrain generation state while allowing installed chunks to await neighbors. */
    private boolean hasTerrainCapacity() {
        return this.terrainGenerationRequests.size() < ACTIVE_CHUNK_CAPACITY;
    }

    /**
     * Installs a completed chunk and removes its large generation-only state.
     */
    private void finishChunk(Iterator<GenerationChunk> iterator, GenerationChunk chunk) {
        if (!chunk.takeOwner()) {
            return;
        }

        try {
            try {
                Chunk targetChunk = chunk.getChunk();
                Chunk generatedChunk = chunk.generatedChunk();
                if (targetChunk == null || generatedChunk == null) {
                    throw new IllegalStateException("Completed generation is missing its source or generated chunk");
                }
                targetChunk.markDirty();

                chunk.releasePrimer();
                chunk.clearGeneratedChunk();
                chunk.clearTask();
            } finally {
                chunk.releaseOwner();
            }
        } catch (Throwable failure) {
            this.failChunk(iterator, chunk, failure);
            return;
        }

        long chunkKey = ChunkPos.asLong(chunk.getX(), chunk.getZ());
        this.terrainGenerationRequests.remove(chunkKey);
        CompletableFuture<GenerationChunkInterface> request = this.pendingRequests.remove(chunkKey);
        this.pendingTerrainRequests.remove(chunkKey);
        this.fullGenerationRequests.remove(chunkKey);
        this.resumeAfterTerrain.remove(chunkKey);
        iterator.remove();
        this.resyncWatchingPlayers(chunk.getX(), chunk.getZ());
        if (request != null) {
            request.complete(chunk);
        }
    }

    /**
     * Removes a failed chunk from the active set and completes its request exceptionally.
     */
    private void failChunk(Iterator<GenerationChunk> iterator, GenerationChunk chunk, Throwable failure) {
        iterator.remove();
        this.completeFailedRequest(chunk, failure);
    }

    /**
     * Removes a finished chunk whose request was cancelled because it unloaded.
     */
    private void discardActiveChunk(Iterator<GenerationChunk> iterator, GenerationChunk chunk) {
        if (!chunk.takeOwner()) {
            return;
        }
        try {
            chunk.discard();
        } finally {
            chunk.releaseOwner();
        }
        long chunkKey = ChunkPos.asLong(chunk.getX(), chunk.getZ());
        this.terrainGenerationRequests.remove(chunkKey);
        this.pendingRequests.remove(chunkKey);
        iterator.remove();
    }

    /**
     * Removes a failed chunk from the active set.
     */
    private void failActiveChunk(GenerationChunk chunk, Throwable failure) {
        this.activeChunks.remove(chunk);
        this.terrainGenerationRequests.remove(ChunkPos.asLong(chunk.getX(), chunk.getZ()));
        this.completeFailedRequest(chunk, failure);
    }

    /**
     * Releases chunk buffers and reports its failure to the caller.
     */
    private void completeFailedRequest(GenerationChunk chunk, Throwable failure) {
        if (chunk.takeOwner()) {
            try {
                chunk.discard();
            } finally {
                chunk.releaseOwner();
            }
        }

        long chunkKey = ChunkPos.asLong(chunk.getX(), chunk.getZ());
        this.terrainGenerationRequests.remove(chunkKey);
        this.pendingTargetChunks.remove(chunkKey);
        this.fullGenerationRequests.remove(chunkKey);
        this.resumeAfterTerrain.remove(chunkKey);
        CompletableFuture<Chunk> terrainRequest = this.pendingTerrainRequests.remove(chunkKey);
        if (terrainRequest != null) {
            terrainRequest.completeExceptionally(failure);
        }
        CompletableFuture<GenerationChunkInterface> request = this.pendingRequests.remove(chunkKey);
        if (request != null) {
            request.completeExceptionally(failure);
        }
        this.chunkProvider.failChunk(chunk.getX(), chunk.getZ(), failure);
        LOGGER.error("Chunk generation failed at {}, {} in dimension {}", chunk.getX(), chunk.getZ(),
            this.world.provider.getDimension(), failure);
    }

    /**
     * Completes a queued request that cannot be admitted to the generation pipeline.
     */
    private void failPendingRequest(long chunkKey, Throwable failure) {
        this.pendingTargetChunks.remove(chunkKey);
        this.fullGenerationRequests.remove(chunkKey);
        this.resumeAfterTerrain.remove(chunkKey);
        CompletableFuture<Chunk> terrainRequest = this.pendingTerrainRequests.remove(chunkKey);
        if (terrainRequest != null) {
            terrainRequest.completeExceptionally(failure);
        }
        CompletableFuture<GenerationChunkInterface> request = this.pendingRequests.remove(chunkKey);
        if (request != null) {
            request.completeExceptionally(failure);
        }
        this.chunkProvider.failChunk(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey), failure);
        LOGGER.error("Chunk generation request failed for {} in dimension {}", chunkKey,
            this.world.provider.getDimension(), failure);
    }

    /** Completes a terrain dependency as soon as its sections and biome data are installed. */
    private void completeTerrainRequest(GenerationChunk chunk) {
        long chunkKey = ChunkPos.asLong(chunk.getX(), chunk.getZ());
        CompletableFuture<Chunk> terrainRequest = this.pendingTerrainRequests.get(chunkKey);
        if (terrainRequest == null || !chunk.takeOwner()) {
            return;
        }
        Chunk targetChunk;
        try {
            targetChunk = chunk.getChunk();
        } finally {
            chunk.releaseOwner();
        }
        this.pendingTerrainRequests.remove(chunkKey);
        terrainRequest.complete(targetChunk);
    }

    /** Releases generation state after a terrain-only request without populating its chunk. */
    private void finishTerrainOnly(Iterator<GenerationChunk> iterator, GenerationChunk chunk, long chunkKey) {
        if (!chunk.takeOwner()) {
            return;
        }
        try {
            CompletableFuture<GenerationChunkInterface> generationRequest = this.pendingRequests.remove(chunkKey);
            if (generationRequest != null) {
                generationRequest.complete(chunk);
            }
            chunk.releasePrimer();
            chunk.clearGeneratedChunk();
            chunk.clearTask();
            chunk.discard();
        } finally {
            chunk.releaseOwner();
        }

        this.pendingRequests.remove(chunkKey);
        this.pendingTargetChunks.remove(chunkKey);
        iterator.remove();
    }

    /**
     * Sends completed section data again to clients that may have received the placeholder chunk.
     */
    private void resyncWatchingPlayers(int chunkX, int chunkZ) {
        net.minecraft.server.management.PlayerChunkMapEntry entry =
            this.world.getPlayerChunkMap().getEntry(chunkX, chunkZ);
        if (entry == null || !entry.isSentToPlayers()) {
            return;
        }

        for (net.minecraft.entity.player.EntityPlayerMP player : entry.getWatchingPlayers()) {
            entry.sendToPlayer(player);
        }
    }

    /**
     * Extracts a failure from a completed future without leaving its wrapper exception.
     */
    private static Throwable taskFailure(CompletableFuture<?> task) {
        try {
            task.join();
            return new IllegalStateException("Generation task failed without a cause");
        } catch (CompletionException exception) {
            return exception.getCause() == null ? exception : exception.getCause();
        } catch (java.util.concurrent.CancellationException exception) {
            return exception;
        }
    }

    /**
     * Removes completion wrappers before a dependent task future is failed.
     */
    private static Throwable unwrapFailure(Throwable failure) {
        if ((failure instanceof CompletionException || failure instanceof ExecutionException)
            && failure.getCause() != null) {
            return failure.getCause();
        }
        return failure;
    }

    /**
     * Creates an already failed future for requests submitted after world shutdown.
     */
    private static <T> CompletableFuture<T> failedFuture(Throwable failure) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(failure);
        return future;
    }
}
