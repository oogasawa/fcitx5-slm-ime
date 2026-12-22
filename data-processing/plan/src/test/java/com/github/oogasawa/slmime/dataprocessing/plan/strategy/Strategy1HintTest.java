package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Strategy1HintTest {

    private static final List<String> ARGUMENTS =
            Strategy1Hint.trainPyArguments(Path.of("/data"), Path.of("/train"));

    @Test
    void oneStepHasTheRowsOfStrategy1V2InPartsThatFitTheGpu() {
        assertEquals("1024", value("--batch-size"));
        assertEquals("8", value("--accum-steps"));
    }

    @Test
    void theRunUsesBf16AndCanBeResumedInsideAnEpoch() {
        assertEquals("bf16", value("--amp"));
        assertEquals("500", value("--save-every-steps"));
        assertEquals("/data/strategy1/hint", value("--data-dir"));
        assertEquals("/train/checkpoints", value("--checkpoint-dir"));
        assertEquals("strategy1-v4", value("--run-name"));
    }

    private static String value(String option) {
        return ARGUMENTS.get(ARGUMENTS.indexOf(option) + 1);
    }
}
