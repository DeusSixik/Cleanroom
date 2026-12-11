package com.cleanroommc.generator_accelerator.debug;

import com.cleanroommc.generator_accelerator.generator.step.GenerationStepRegister;

public class GABoot {

    public static void boot() {
        System.out.println("Starting GABoot: " + GenerationStepRegister.lock().length);
    }
}
