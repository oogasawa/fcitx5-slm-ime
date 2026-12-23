package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KanjiInferenceTest {

    private static final String MODEL_DIR = "model.dir";

    private static final String OPT_OUT = "OPT_OUT_TRACKING";

    /**
     * DJL sends a usage report to AWS when it loads an engine (it asks the EC2 metadata service first), unless it is
     * told not to. An input method must not do that, so the entry of the jar opts out before anything is loaded.
     */
    @Test
    void mainOptsOutOfDjlTracking(@TempDir Path emptyModelDir) {
        String optOut = System.clearProperty(OPT_OUT);
        String modelDir = System.setProperty(MODEL_DIR, emptyModelDir.toString());
        try {
            // there is no model in the directory, so the conversion of the reading fails
            assertThrows(Exception.class, () -> KanjiInference.main(new String[] {"a"}));

            assertEquals("true", System.getProperty(OPT_OUT));
        } finally {
            restore(OPT_OUT, optOut);
            restore(MODEL_DIR, modelDir);
        }
    }

    private static void restore(String property, String value) {
        if (value == null) {
            System.clearProperty(property);
        } else {
            System.setProperty(property, value);
        }
    }
}
