package com.cleanroommc.generator_accelerator.api.generator;

import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;

import javax.annotation.Nullable;
import java.util.concurrent.CompletableFuture;

public interface GenerationChunkInterface {

    boolean isGenerated();

    int getX();

    int getZ();

    ChunkGenerationStep step();

    ChunkPrimer primer();

    Chunk generatedChunk();

    /** Stores the vanilla chunk produced by the terrain generation step. */
    void setGeneratedChunk(Chunk generatedChunk);

    @Nullable
    Chunk getChunk();

    default boolean isCurrentStep(ChunkGenerationStep step) {
        return isCurrentStep(step.ordinal());
    }

    default boolean isCurrentStep(int stepOrdinal) {
        return step().ordinal() == stepOrdinal;
    }

    default boolean isStepDoneOrMore(ChunkGenerationStep step) {
        return isStepDoneOrMore(step.ordinal());
    }

    default boolean isStepDoneOrMore(int stepOrdinal) {
        return step().ordinal() >= stepOrdinal;
    }

    boolean takeOwner();

    void acquireOwner();

    boolean releaseOwner();

    void checkOwner() throws IllegalStateException;

    void setTask(CompletableFuture<GenerationChunkInterface> currentTask);

    boolean isComplete();
}
