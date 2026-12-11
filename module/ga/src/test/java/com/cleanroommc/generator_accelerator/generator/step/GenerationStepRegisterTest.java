package com.cleanroommc.generator_accelerator.generator.step;

import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Checks prerequisite compilation and successor links in the generation-step registry. */
class GenerationStepRegisterTest {

    /** Verifies root, chained, and joined prerequisites produce the expected task graph. */
    @Test
    void lock_registeredPrerequisites_compilesLayersAndSuccessors() {
        ChunkGenerationStep.Task noOpTask = (world, chunk, collection, generatorThread, mainThread) ->
                CompletableFuture.completedFuture(chunk);
        ChunkGenerationStep first = GenerationStepRegister.register(noOpTask);
        ChunkGenerationStep second = GenerationStepRegister.registerAfter(first, noOpTask);
        ChunkGenerationStep joined = GenerationStepRegister.registerAfter(
                noOpTask,
                GenerationStepRegister.SURFACE,
                second);

        GenerationTask[] tasks = GenerationStepRegister.lock();

        assertEquals(-1, GenerationStepRegister.EMPTY.ordinal());
        assertEquals(0, GenerationStepRegister.SURFACE.ordinal());
        assertEquals(0, first.ordinal());
        assertEquals(1, second.ordinal());
        assertEquals(2, joined.ordinal());
        assertEquals(Integer.MAX_VALUE, GenerationStepRegister.FULL.ordinal());

        assertArrayEquals(
                new ChunkGenerationStep[]{GenerationStepRegister.SURFACE, first},
                taskFor(tasks, GenerationStepRegister.EMPTY).nextStep());
        assertArrayEquals(new ChunkGenerationStep[]{second}, taskFor(tasks, first).nextStep());
        assertArrayEquals(new ChunkGenerationStep[]{joined}, taskFor(tasks, second).nextStep());
        assertArrayEquals(new ChunkGenerationStep[]{joined}, taskFor(tasks, GenerationStepRegister.SURFACE).nextStep());
        assertArrayEquals(new ChunkGenerationStep[]{GenerationStepRegister.FULL}, taskFor(tasks, joined).nextStep());
        assertSame(GenerationStepRegister.FULL, tasks[tasks.length - 1].step());
    }

    /** Finds the compiled task belonging to a step by handle identity. */
    private static GenerationTask taskFor(GenerationTask[] tasks, ChunkGenerationStep step) {
        return Arrays.stream(tasks)
                .filter(task -> task.step() == step)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No compiled task for the requested step"));
    }
}
