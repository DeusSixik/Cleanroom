package com.cleanroommc.generator_accelerator.api.generator.step;

import com.cleanroommc.generator_accelerator.api.generator.GenerationChunkInterface;
import com.cleanroommc.generator_accelerator.api.generator.GenerationWorld;
import com.cleanroommc.generator_accelerator.generator.storage.GenerationZoneCollection;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.minecraft.util.math.ChunkPos;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;

/**
 * A single operation in the chunk-generation pipeline.
 */
public interface ChunkGenerationStep {

    /**
     * Returns the radius of neighboring chunks this step reads, measured in chunks.
     *
     * @return nonnegative chunk radius.
     */
    int radius();

    /**
     * Returns the shape used to collect this step's neighboring chunks.
     *
     * @return collection shape, or null when the step has no neighborhood requirement.
     */
    ZoneType zoneType();

    /**
     * Returns the topological layer assigned by {@code GenerationStepRegister.lock()}.
     *
     * @return zero-based layer for registered steps; sentinel steps may use negative or maximum values.
     */
    int ordinal();

    /**
     * Returns the asynchronous work executed at this step.
     *
     * @return the task associated with this step.
     */
    Task task();

    /**
     * Asynchronous work associated with one generation step.
     */
    @FunctionalInterface
    interface Task {

        /**
         * Runs the step for a chunk.
         *
         * @param world           world-generation context.
         * @param chunk           chunk currently being generated.
         * @param collection      collected neighboring chunks, when requested by the step.
         * @param generatorThread executor for generation work.
         * @param mainThread      executor for accessing or changing world and chunk data on the server thread.
         * @return a future completed with the chunk after the step finishes.
         */
        CompletableFuture<GenerationChunkInterface> run(GenerationWorld world, GenerationChunkInterface chunk,
                                                        GenerationZoneCollection collection, ExecutorService generatorThread,
                                                        Executor mainThread);

        default CompletableFuture<GenerationChunkInterface> runInternal(GenerationWorld world, GenerationChunkInterface chunk,
                                                                        GenerationZoneCollection collection, ExecutorService generatorThread,
                                                                        Executor mainThread) {
            chunk.acquireOwner();
            try {
                final CompletableFuture<GenerationChunkInterface> task = run(world, chunk, collection, generatorThread, mainThread);
                chunk.setTask(task);
                return task;
            } finally {
                chunk.releaseOwner();
            }
        }
    }

    /**
     * Describes which chunk coordinates a generation step requires.
     */
    abstract class ZoneType {

        /**
         * Collects a square extending the supplied radius from the center chunk in each direction.
         */
        public static final ZoneType SQUARE = new ZoneType() {

            /** {@inheritDoc} */
            @Override
            public long[] collectPositions(int radius, int chunkX, int chunkZ) {
                LongLinkedOpenHashSet positions = new LongLinkedOpenHashSet();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        positions.add(ChunkPos.asLong(chunkX + dx, chunkZ + dz));
                    }
                }
                return positions.toLongArray();
            }
        };

        /**
         * Collects a circle with the supplied radius, including the center chunk.
         */
        public static final ZoneType CIRCLE = new ZoneType() {

            /** {@inheritDoc} */
            @Override
            public long[] collectPositions(int radius, int chunkX, int chunkZ) {
                LongLinkedOpenHashSet positions = new LongLinkedOpenHashSet();
                long radiusSquared = (long) radius * radius;
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if ((long) dx * dx + (long) dz * dz <= radiusSquared) {
                            positions.add(ChunkPos.asLong(chunkX + dx, chunkZ + dz));
                        }
                    }
                }
                return positions.toLongArray();
            }
        };

        /**
         * Returns packed coordinates required around one target chunk.
         *
         * @param radius neighborhood radius in chunks.
         * @param chunkX target chunk X coordinate.
         * @param chunkZ target chunk Z coordinate.
         * @return packed chunk coordinates, including the center when the radius is zero.
         */
        public abstract long[] collectPositions(int radius, int chunkX, int chunkZ);
    }
}
