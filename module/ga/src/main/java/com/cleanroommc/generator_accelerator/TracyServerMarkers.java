/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.generator_accelerator;

import dev.sixik.tracy.Tracy;

/**
 * Tracy locations used by the server tick and chunk pipeline.
 */
public final class TracyServerMarkers {

    public static final int SERVER_TICK = location("Server Tick", "MinecraftServer.tick");
    public static final int SERVER_UPDATE = location("Server Update", "MinecraftServer.updateTimeLightAndEntities");
    public static final int ENTITY_TICK = location("Entity Tick", "World.updateEntities");
    public static final int WORLD_TICK = location("World Tick", "MinecraftServer.updateTimeLightAndEntities");
    public static final int CHUNK_SOURCE_TICK = location("Chunk Source Tick", "ChunkProviderServer.tick");
    public static final int CHUNK_LOAD = location("Chunk Load", "ChunkProviderServer.loadChunkFromFile");
    public static final int CHUNK_GENERATE = location("Chunk Generate", "ChunkProviderServer.provideChunk");
    public static final int CHUNK_POPULATE = location("Chunk Populate", "Chunk.populate");
    public static final int CHUNK_SAVE = location("Chunk Save", "ChunkProviderServer.saveChunkData");
    public static final int CHUNK_IO = location("Chunk IO", "AnvilChunkLoader.writeNextIO");
    public static final int SERVER_SAVE = location("Server Save", "MinecraftServer.tick");
    public static final int SERVER_JOBS = location("Server Jobs", "MinecraftServer.updateTimeLightAndEntities");
    public static final int NETWORK_TICK = location("Network Tick", "MinecraftServer.updateTimeLightAndEntities");
    public static final int PLAYER_TICK = location("Player Tick", "MinecraftServer.updateTimeLightAndEntities");

    private TracyServerMarkers() {
    }

    private static int location(String name, String function) {
        return Tracy.registerLocation(name, function, "Cleanroom", 1, 0x40A0FF);
    }
}
