package com.cleanroommc.generator_accelerator.api;

public interface ModernWorldGenerator {

    default int ga$cellNoiseX() {
        return 4;
    }

    default int ga$cellNoiseY() {
        return 8;
    }

    default int ga$cellNoiseZ() {
        return 4;
    }

    default int ga$getHeight() {
        return 512;
    }

    default int ga$getSectionsCount() {
        return (ga$getHeight() + 15) >>> 4;
    }
}
