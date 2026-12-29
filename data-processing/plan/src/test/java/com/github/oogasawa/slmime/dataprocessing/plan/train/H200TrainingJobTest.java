package com.github.oogasawa.slmime.dataprocessing.plan.train;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The script of {@link H200TrainingJob}. The tests do not run it and use no GPU. */
class H200TrainingJobTest {

    private static final H200TrainingJob FOUR_GPUS =
            new H200TrainingJob("strategy3-v2", List.of(0, 1, 2, 3), TrainingSettings.SHARED);

    @Test
    void theScriptUsesOnlyTheGivenGpusWithOneProcessEach() {
        String script = FOUR_GPUS.script();
        assertTrue(script.contains("export CUDA_VISIBLE_DEVICES=0,1,2,3\n"), script);
        assertTrue(script.contains("venv/bin/torchrun --standalone --nproc_per_node=4 train.py "), script);
    }

    @Test
    void theStepAndTheTokenizingProcessesAreThoseOfTheSharedSettings() {
        String script = FOUR_GPUS.script();
        assertTrue(script.contains(" --batch-size 1024 "), script);
        assertTrue(script.contains(" --num-workers 6 "), script);
        assertTrue(script.contains(" --run-name strategy3-v2 "), script);
    }

    @Test
    void theCheckpointIsTheOneTheB200JobOfTheSameRunWrites() {
        assertEquals(new B200TrainingJob("strategy3-v2", 2, "500G", "3-00:00:00", TrainingSettings.SHARED)
                .bestCheckpoint().file(), FOUR_GPUS.bestCheckpoint().file());
    }

    @Test
    void noGpuIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new H200TrainingJob("strategy3-v2", List.of(), TrainingSettings.SHARED));
    }
}
