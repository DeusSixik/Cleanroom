package com.cleanroommc.generator_accelerator.generator.step;

import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;

public record GenerationTask(ChunkGenerationStep step, ChunkGenerationStep[] nextStep) {
}
