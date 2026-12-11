package com.cleanroommc.generator_accelerator.generator.chunk;

import com.cleanroommc.generator_accelerator.generator.step.GenerationStepRegister;
import net.minecraft.init.Bootstrap;
import net.minecraft.world.chunk.ChunkPrimer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GenerationChunkTest {

    @BeforeAll
    static void initializeMinecraftRegistries() {
        Bootstrap.register();
    }

    @Test
    void clearGenerationBuffers_afterFinalStep_releasesPrimerAndTask() {
        GenerationChunk chunk = new GenerationChunk(null, 0, 0, new ChunkPrimer(512));
        assertTrue(chunk.takeOwner());
        chunk.setTask(CompletableFuture.completedFuture(chunk));
        chunk.updateStep(GenerationStepRegister.FULL);
        chunk.releasePrimer();
        chunk.clearTask();
        chunk.releaseOwner();

        assertTrue(chunk.isGenerated());
        assertTrue(chunk.isComplete());
        assertNull(chunk.currentTask());
        assertTrue(chunk.takeOwner());
        assertThrows(IllegalStateException.class, chunk::primer);
        chunk.releaseOwner();
    }

    @Test
    void acquireOwner_whenAnotherThreadOwnsChunk_waitsUntilOwnershipIsReleased() throws Exception {
        GenerationChunk chunk = new GenerationChunk(null, 0, 0, new ChunkPrimer(512));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch acquireStarted = new CountDownLatch(1);
        CountDownLatch acquired = new CountDownLatch(1);

        try {
            assertTrue(chunk.takeOwner());
            worker.submit(() -> {
                acquireStarted.countDown();
                chunk.acquireOwner();
                try {
                    acquired.countDown();
                } finally {
                    chunk.releaseOwner();
                }
            });

            assertTrue(acquireStarted.await(1, TimeUnit.SECONDS));
            assertFalse(acquired.await(50, TimeUnit.MILLISECONDS));
            assertTrue(chunk.releaseOwner());
            assertTrue(acquired.await(1, TimeUnit.SECONDS));
        } finally {
            while (chunk.releaseOwner()) {
            }
            worker.shutdownNow();
        }
    }
}
