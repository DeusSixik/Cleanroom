package com.cleanroommc.generator_accelerator.generator.chunk;

import com.cleanroommc.generator_accelerator.api.generator.GenerationChunkInterface;
import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;
import com.cleanroommc.generator_accelerator.generator.step.GenerationStepRegister;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;

public class GenerationChunk implements GenerationChunkInterface {

    private final ReentrantLock lock = new ReentrantLock();

    private @Nullable Chunk chunk;
    private volatile ChunkGenerationStep step;
    private volatile CompletableFuture<GenerationChunkInterface> currentTask;
    private @Nullable ChunkPrimer primer;
    private @Nullable Chunk generatedChunk;


    private final int x;
    private final int z;

    public GenerationChunk(Chunk ownChunk, int x, int z, ChunkPrimer primer) {
        this(ownChunk, GenerationStepRegister.EMPTY, x, z, primer);
    }

    public GenerationChunk(Chunk ownChunk, int x, int z) {
        this(ownChunk, GenerationStepRegister.EMPTY, x, z, null);
    }

    public GenerationChunk(Chunk ownChunk, ChunkGenerationStep step, int x, int z, @Nullable ChunkPrimer primer) {
        this.chunk = ownChunk;
        this.step = step;
        this.primer = primer;
        this.x = x;
        this.z = z;
    }

    @Override
    public boolean isGenerated() {
        if (step != GenerationStepRegister.FULL) {
            return false;
        }

        CompletableFuture<GenerationChunkInterface> task = currentTask;
        return task == null || task.isDone() && !task.isCompletedExceptionally() && !task.isCancelled();
    }

    @Override
    public int getX() {
        return x;
    }

    @Override
    public int getZ() {
        return z;
    }

    @Override
    public ChunkGenerationStep step() {
        return step;
    }

    @Override
    public ChunkPrimer primer() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }
        if (primer == null) {
            Chunk targetChunk = this.chunk;
            if (targetChunk == null) {
                throw new IllegalStateException("Chunk has already been discarded");
            }
            this.primer = new ChunkPrimer(targetChunk.getWorld().ga$getHeight());
        }
        return this.primer;
    }

    @Override
    public @Nullable Chunk getChunk() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }
        return chunk;
    }

    @Override
    public boolean takeOwner() {
        return lock.tryLock();
    }

    @Override
    public void acquireOwner() {
        lock.lock();
    }

    @Override
    public boolean releaseOwner() {
        if (!lock.isHeldByCurrentThread()) return false;
        lock.unlock();
        return true;
    }

    @Override
    public void checkOwner() throws IllegalStateException {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }
    }

    public void updateStep(ChunkGenerationStep nextStep) {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        this.step = nextStep;
    }

    @Override
    public void setTask(CompletableFuture<GenerationChunkInterface> currentTask) {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        if (currentTask == null) {
            throw new NullPointerException("currentTask");
        }
        this.currentTask = currentTask;
    }

    @Override
    public boolean isComplete() {
        if(currentTask == null) {
            return this.isGenerated();
        }

        return currentTask.isDone();
    }

    public @Nullable CompletableFuture<GenerationChunkInterface> currentTask() {
        return currentTask;
    }

    @Override
    public void setGeneratedChunk(Chunk generatedChunk) {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        this.generatedChunk = generatedChunk;
    }

    @Override
    public Chunk generatedChunk() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }
        if (generatedChunk == null) {
            throw new IllegalStateException("Generated chunk is not available yet");
        }
        return generatedChunk;
    }

    public void clearGeneratedChunk() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        this.generatedChunk = null;
    }

    public void releasePrimer() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        this.primer = null;
    }

    public void clearTask() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        this.currentTask = null;
    }

    public void discard() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalStateException("Required owner thread.");
        }

        this.chunk = null;
        this.primer = null;
        this.generatedChunk = null;
        this.currentTask = null;
    }
}
