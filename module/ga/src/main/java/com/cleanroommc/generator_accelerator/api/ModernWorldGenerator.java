package com.cleanroommc.generator_accelerator.api;

public interface ModernWorldGenerator {

    default int ga$getHeight() {
        return 300;
    }

    default int ga$getSectionsCount() {
        return (ga$getHeight() + 15) >>> 4;
    }
}
