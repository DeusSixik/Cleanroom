package com.cleanroommc.generator_accelerator.generator.step;

import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep;
import com.cleanroommc.generator_accelerator.api.generator.step.ChunkGenerationStep.ZoneType;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.fml.common.registry.GameRegistry;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Registers chunk-generation steps and compiles their prerequisite graph into ordered tasks.
 *
 * <p>Prerequisites belong to this registry. A {@link ChunkGenerationStep} describes a task and its
 * execution settings, while registration calls describe which steps must complete before it.
 */
public final class GenerationStepRegister {

    /**
     * Task that completes without changing the chunk.
     */
    public static final ChunkGenerationStep.Task EMPTY_TASK = (world, chunk, collection, generatorThread, mainThread) ->
        CompletableFuture.completedFuture(chunk);

    /**
     * Steps registered before {@link #lock()} compiles the graph.
     */
    private static final List<Registration> REGISTRATIONS = new ArrayList<>();

    /**
     * Compiled task array, available only after the graph is locked.
     */
    private static GenerationTask[] tasks;

    /**
     * Indicates whether registration has been closed and compiled.
     */
    private static boolean locked;

    /**
     * Initial step that precedes every root generation step.
     */
    public static final ChunkGenerationStep EMPTY = new Step(-1, 0, null, EMPTY_TASK);

    /**
     * Generates terrain, biome surfaces, caves, ravines, and terrain-stage structures.
     */
    public static final ChunkGenerationStep SURFACE = registerAfter(EMPTY, (world, chunk, collection, executor, main) ->
        CompletableFuture.supplyAsync(() -> {
            chunk.acquireOwner();
            try {
                Chunk targetChunk = chunk.getChunk();
                WorldServer server = (WorldServer) targetChunk.getWorld();
                IChunkGenerator providerGenerator = server.getChunkProvider().chunkGenerator;
                if (providerGenerator == null) {
                    throw new IllegalStateException("World has no chunk generator");
                }
                Chunk generatedChunk;
                synchronized (providerGenerator) {
                    generatedChunk = providerGenerator.generateChunk(chunk.getX(), chunk.getZ());
                }
                chunk.setGeneratedChunk(generatedChunk);
                return chunk;
            } finally {
                chunk.releaseOwner();
            }
        }, executor));

    /** Installs the generated sections before any step reads neighboring terrain. */
    public static final ChunkGenerationStep INSTALL = registerAfter(SURFACE, (world, chunk, collection, executor, main) -> {
        Chunk targetChunk = chunk.getChunk();
        Chunk generatedChunk = chunk.generatedChunk();
        targetChunk.setStorageArrays(generatedChunk.getBlockStorageArray());
        targetChunk.setHeightMap(generatedChunk.getHeightMap());
        targetChunk.setBiomeArray(generatedChunk.getBiomeArray());
        targetChunk.setLightPopulated(false);
        targetChunk.ga$setTerrainReady(true);
        targetChunk.markDirty();
        return CompletableFuture.completedFuture(chunk);
    });

    /** Runs structures, biome decoration, Forge world generators, spawning, and ice on the server thread. */
    public static final ChunkGenerationStep POPULATE = register(1, ZoneType.SQUARE,
        (world, chunk, collection, executor, main) -> {
            Chunk targetChunk = chunk.getChunk();
            WorldServer server = (WorldServer) targetChunk.getWorld();
            IChunkGenerator providerGenerator = server.getChunkProvider().chunkGenerator;
            synchronized (providerGenerator) {
                providerGenerator.populate(chunk.getX(), chunk.getZ());
                GameRegistry.generateWorld(
                    chunk.getX(), chunk.getZ(), server, providerGenerator, server.getChunkProvider());
            }
            return CompletableFuture.completedFuture(chunk);
        }, INSTALL);

    /** Runs post-population structure passes for chunks whose neighbors are now available. */
    public static final ChunkGenerationStep POST_POPULATE = register(1, ZoneType.SQUARE,
        (world, chunk, collection, executor, main) -> {
            WorldServer server = (WorldServer) chunk.getChunk().getWorld();
            IChunkGenerator providerGenerator = server.getChunkProvider().chunkGenerator;
            synchronized (providerGenerator) {
                providerGenerator.generateStructures(chunk.getChunk(), chunk.getX(), chunk.getZ());
            }
            return CompletableFuture.completedFuture(chunk);
        }, POPULATE);

    /**
     * Completes lighting and marks the GA pipeline finished.
     */
    public static final ChunkGenerationStep FULL = new Step(Integer.MAX_VALUE, 0, null,
        (world, chunk, collection, generatorThread, mainThread) -> {
            Chunk targetChunk = chunk.getChunk();
            targetChunk.checkLight();
            targetChunk.setTerrainPopulated(true);
            targetChunk.markDirty();
            return CompletableFuture.completedFuture(chunk);
        });

    private GenerationStepRegister() {
    }

    /**
     * Registers a step that starts immediately after {@link #EMPTY}.
     *
     * @param task work to run for the step.
     * @return the registered step handle.
     * @throws NullPointerException  if {@code task} is null.
     * @throws IllegalStateException if registration has already been locked.
     */
    public static synchronized ChunkGenerationStep register(ChunkGenerationStep.Task task) {
        return register(0, null, task);
    }

    /**
     * Registers a step that starts after one prerequisite.
     *
     * @param prerequisite step that must complete first.
     * @param task         work to run for the new step.
     * @return the registered step handle.
     * @throws NullPointerException  if the prerequisite or task is null.
     * @throws IllegalStateException if registration has already been locked.
     */
    public static synchronized ChunkGenerationStep registerAfter(
        ChunkGenerationStep prerequisite,
        ChunkGenerationStep.Task task) {
        return register(0, null, task, prerequisite);
    }

    /**
     * Registers a step that starts after all supplied prerequisites.
     *
     * <p>If no prerequisites are supplied, the step starts after {@link #EMPTY}.
     *
     * @param task          work to run for the new step.
     * @param prerequisites steps that must all complete first.
     * @return the registered step handle.
     * @throws NullPointerException  if the task, prerequisite array, or any prerequisite is null.
     * @throws IllegalStateException if registration has already been locked.
     */
    public static synchronized ChunkGenerationStep registerAfter(
        ChunkGenerationStep.Task task,
        ChunkGenerationStep... prerequisites) {
        return register(0, null, task, prerequisites);
    }

    /**
     * Registers a step with an optional chunk neighborhood requirement.
     *
     * @param radius        chunk radius requested by the step, in chunks; must be nonnegative.
     * @param zoneType      shape used to collect neighboring chunks; required when radius is positive.
     * @param task          work to run for the new step.
     * @param prerequisites steps that must all complete before this step.
     * @return the registered step handle.
     * @throws NullPointerException     if the task, prerequisite array, or any prerequisite is null.
     * @throws IllegalArgumentException if the radius is negative or positive without a zone type.
     * @throws IllegalStateException    if registration has already been locked.
     */
    public static synchronized ChunkGenerationStep register(
        int radius,
        @Nullable ZoneType zoneType,
        ChunkGenerationStep.Task task,
        ChunkGenerationStep... prerequisites) {
        if (locked) {
            throw new IllegalStateException("Generation step registration is locked");
        }
        if (radius < 0) {
            throw new IllegalArgumentException("Chunk radius must not be negative");
        }
        if (radius > 0 && zoneType == null) {
            throw new IllegalArgumentException("A zone type is required for a positive chunk radius");
        }

        Objects.requireNonNull(task, "task");
        List<ChunkGenerationStep> registeredPrerequisites = copyPrerequisites(prerequisites);
        Step step = new Step(0, radius, zoneType, task);
        REGISTRATIONS.add(new Registration(step, registeredPrerequisites));
        return step;
    }

    /**
     * Validates and compiles all registered steps into a deterministic task sequence.
     *
     * <p>The ordinal of each step is one greater than the largest prerequisite ordinal. Steps at
     * the same ordinal can run independently. Root steps receive {@code EMPTY} as their implicit
     * prerequisite. A step with no dependents transitions to {@link #FULL}.
     *
     * @return a copy of the compiled tasks, beginning with {@link #EMPTY} and ending with
     * {@link #FULL}.
     * @throws IllegalArgumentException if a prerequisite is unregistered or is {@link #FULL}.
     * @throws IllegalStateException    if the prerequisite graph contains a cycle.
     */
    public static synchronized GenerationTask[] lock() {
        if (locked) {
            return tasks.clone();
        }

        Set<ChunkGenerationStep> knownSteps = Collections.newSetFromMap(new IdentityHashMap<>());
        knownSteps.add(EMPTY);
        for (Registration registration : REGISTRATIONS) {
            knownSteps.add(registration.step());
        }

        Map<ChunkGenerationStep, Registration> registrationByStep = new IdentityHashMap<>();
        for (Registration registration : REGISTRATIONS) {
            registrationByStep.put(registration.step(), registration);
        }
        validatePrerequisites(knownSteps);

        Map<ChunkGenerationStep, Integer> ordinalByStep = new IdentityHashMap<>();
        Set<ChunkGenerationStep> visitingSteps = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Registration registration : REGISTRATIONS) {
            int ordinal = ordinalOf(registration.step(), registrationByStep, ordinalByStep, visitingSteps);
            registration.step().setOrdinal(ordinal);
        }

        Registration[] orderedRegistrations = REGISTRATIONS.toArray(new Registration[0]);
        Arrays.sort(orderedRegistrations,
            Comparator.comparingInt((Registration registration) -> registration.step().ordinal())
                .thenComparingInt(registration -> registration.step().radius()));

        Map<ChunkGenerationStep, List<ChunkGenerationStep>> nextSteps = new IdentityHashMap<>();
        for (Registration registration : orderedRegistrations) {
            for (ChunkGenerationStep prerequisite : registration.prerequisites()) {
                nextSteps.computeIfAbsent(prerequisite, ignored -> new ArrayList<>())
                    .add(registration.step());
            }
        }

        GenerationTask[] compiledTasks = new GenerationTask[orderedRegistrations.length + 2];
        compiledTasks[0] = new GenerationTask(EMPTY, nextOf(nextSteps, EMPTY));
        for (int index = 0; index < orderedRegistrations.length; index++) {
            ChunkGenerationStep step = orderedRegistrations[index].step();
            compiledTasks[index + 1] = new GenerationTask(step, nextOf(nextSteps, step));
        }
        compiledTasks[compiledTasks.length - 1] = new GenerationTask(FULL, new ChunkGenerationStep[0]);

        tasks = compiledTasks;
        locked = true;
        REGISTRATIONS.clear();
        return tasks.clone();
    }

    /**
     * Returns the compiled task sequence after registration has been locked.
     *
     * @return a copy of the compiled task array.
     * @throws IllegalStateException if {@link #lock()} has not been called.
     */
    public static synchronized GenerationTask[] tasks() {
        if (!locked) {
            throw new IllegalStateException("Generation step registration is not locked");
        }
        return tasks.clone();
    }

    public static ChunkGenerationStep nextStep(ChunkGenerationStep step) {

        for (int i = 0; i < tasks.length; i++) {
            if (step.ordinal() < tasks[i].step().ordinal()) {
                return tasks[i].step();
            }
        }

        return null;
    }

    /**
     * Copies prerequisites, replacing an empty list with the initial step and removing duplicates.
     *
     * @param prerequisites supplied prerequisite handles.
     * @return immutable prerequisite list preserving the supplied order.
     * @throws NullPointerException if the array or any entry is null.
     */
    private static List<ChunkGenerationStep> copyPrerequisites(ChunkGenerationStep[] prerequisites) {
        Objects.requireNonNull(prerequisites, "prerequisites");
        if (prerequisites.length == 0) {
            return Collections.singletonList(EMPTY);
        }

        Set<ChunkGenerationStep> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<ChunkGenerationStep> copy = new ArrayList<>(prerequisites.length);
        for (ChunkGenerationStep prerequisite : prerequisites) {
            Objects.requireNonNull(prerequisite, "prerequisite");
            if (seen.add(prerequisite)) {
                copy.add(prerequisite);
            }
        }
        return List.copyOf(copy);
    }

    /**
     * Rejects prerequisite handles that cannot be part of this registry's graph.
     *
     * @param knownSteps identity set of the initial and registered step handles.
     * @throws IllegalArgumentException if a prerequisite is {@link #FULL} or is not registered.
     */
    private static void validatePrerequisites(Set<ChunkGenerationStep> knownSteps) {
        for (Registration registration : REGISTRATIONS) {
            for (ChunkGenerationStep prerequisite : registration.prerequisites()) {
                if (prerequisite == FULL) {
                    throw new IllegalArgumentException("FULL cannot be a prerequisite");
                }
                if (!knownSteps.contains(prerequisite)) {
                    throw new IllegalArgumentException("Prerequisite step is not registered");
                }
            }
        }
    }

    /**
     * Computes one step's topological ordinal and detects cycles in its prerequisite chain.
     *
     * @param step               step whose ordinal is being computed.
     * @param registrationByStep registrations indexed by step identity.
     * @param ordinalByStep      completed ordinal cache indexed by step identity.
     * @param visitingSteps      identity set of steps on the current recursion path.
     * @return zero for a root step, otherwise one greater than its latest prerequisite.
     * @throws IllegalStateException if a cycle is found.
     */
    private static int ordinalOf(
        ChunkGenerationStep step,
        Map<ChunkGenerationStep, Registration> registrationByStep,
        Map<ChunkGenerationStep, Integer> ordinalByStep,
        Set<ChunkGenerationStep> visitingSteps) {
        if (step == EMPTY) {
            return -1;
        }

        Integer cachedOrdinal = ordinalByStep.get(step);
        if (cachedOrdinal != null) {
            return cachedOrdinal;
        }
        if (!visitingSteps.add(step)) {
            throw new IllegalStateException("Cycle in generation step prerequisites");
        }

        Registration registration = registrationByStep.get(step);
        int latestPrerequisiteOrdinal = -1;
        for (ChunkGenerationStep prerequisite : registration.prerequisites()) {
            latestPrerequisiteOrdinal = Math.max(latestPrerequisiteOrdinal,
                ordinalOf(prerequisite, registrationByStep, ordinalByStep, visitingSteps));
        }

        visitingSteps.remove(step);
        int ordinal = latestPrerequisiteOrdinal + 1;
        ordinalByStep.put(step, ordinal);
        return ordinal;
    }

    /**
     * Returns a step's successors, routing terminal steps to {@link #FULL}.
     *
     * @param nextSteps successor map indexed by prerequisite identity.
     * @param step      step whose successors are requested.
     * @return successor handles or a single {@link #FULL} handle when there are no successors.
     */
    private static ChunkGenerationStep[] nextOf(
        Map<ChunkGenerationStep, List<ChunkGenerationStep>> nextSteps,
        ChunkGenerationStep step) {
        List<ChunkGenerationStep> successors = nextSteps.get(step);
        if (successors == null || successors.isEmpty()) {
            return new ChunkGenerationStep[]{FULL};
        }
        return successors.toArray(new ChunkGenerationStep[0]);
    }

    /**
     * Holds a registered step and its prerequisites until the graph is compiled.
     */
    private record Registration(Step step, List<ChunkGenerationStep> prerequisites) {
    }

    /**
     * Step implementation whose ordinal is assigned when the registry is locked.
     */
    private static final class Step implements ChunkGenerationStep {

        /**
         * Step's assigned topological layer, initially zero for uncompiled steps.
         */
        private int ordinal;

        /**
         * Number of neighboring chunks requested by this step, measured in chunks.
         */
        private final int radius;

        /**
         * Shape used to collect the requested chunk neighborhood, or null when radius is zero.
         */
        private final @Nullable ZoneType zoneType;

        /**
         * Work executed when the chunk reaches this step.
         */
        private final Task task;

        /**
         * Creates a step handle with its execution metadata.
         *
         * @param ordinal  topological layer assigned at registration or graph compilation.
         * @param radius   neighboring chunk radius, in chunks.
         * @param zoneType neighborhood shape, or null when no neighborhood is requested.
         * @param task     asynchronous work associated with the step.
         */
        private Step(int ordinal, int radius, @Nullable ZoneType zoneType, Task task) {
            this.ordinal = ordinal;
            this.radius = radius;
            this.zoneType = zoneType;
            this.task = task;
        }

        /**
         * Assigns the layer computed from this step's prerequisite graph.
         */
        private void setOrdinal(int ordinal) {
            this.ordinal = ordinal;
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public int radius() {
            return radius;
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public @Nullable ZoneType zoneType() {
            return zoneType;
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public int ordinal() {
            return ordinal;
        }

        /**
         * {@inheritDoc}
         */
        @Override
        public Task task() {
            return task;
        }
    }
}
