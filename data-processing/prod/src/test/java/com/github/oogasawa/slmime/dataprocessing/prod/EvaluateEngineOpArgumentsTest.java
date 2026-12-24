package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** An option without its value at the end of the arguments is an error, not an option to ignore. */
class EvaluateEngineOpArgumentsTest {

    @Test
    void optionWithoutValueAtTheEndPrintsUsageAndReturns2(@TempDir Path tmp) throws Exception {
        PrintStream saved = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        int status;
        try {
            status = new EvaluateEngineOp().run(new String[] {"external", "--system", "mozc", "--benchmark", "b",
                    "--source", tmp.resolve("missing.tsv").toString(), "--out-dir", tmp.resolve("out").toString(),
                    "--count"});
        } finally {
            System.setErr(saved);
        }
        String err = captured.toString(StandardCharsets.UTF_8);
        assertEquals(2, status, err);
        assertTrue(err.contains("usage: "), err);
        assertTrue(err.contains("--count"), err);
    }
}
