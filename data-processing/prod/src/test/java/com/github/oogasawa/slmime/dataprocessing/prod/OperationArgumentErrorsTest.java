package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/**
 * An argument of the wrong kind makes {@code clean-readings} and {@code build-context-data} print the usage and
 * return 2, instead of ending with a stack trace of {@code NumberFormatException}.
 */
class OperationArgumentErrorsTest {

    /** What one run of an operation returned and wrote to the standard error. */
    private record Outcome(int status, String err) {
    }

    /**
     * Runs the operation with the standard error captured.
     *
     * @param op   the operation
     * @param args its arguments
     * @return the status and the text on the standard error
     * @throws Exception when the operation throws
     */
    private static Outcome run(Operation op, String... args) throws Exception {
        PrintStream saved = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            int status = op.run(args);
            return new Outcome(status, captured.toString(StandardCharsets.UTF_8));
        } finally {
            System.setErr(saved);
        }
    }

    @Test
    void buildContextDataRejectsAnIntegerThatIsNotOne() throws Exception {
        Outcome outcome = run(new BuildContextDataOp(), "in", "out", "--context-chars", "abc");
        assertEquals(2, outcome.status());
        assertTrue(outcome.err().contains("usage: "), outcome.err());
        assertTrue(outcome.err().contains("--context-chars"), outcome.err());
    }

    @Test
    void buildContextDataRejectsAnIntegerThatIsNotOneAfterEquals() throws Exception {
        Outcome outcome = run(new BuildContextDataOp(), "in", "out", "--valid-percent=x");
        assertEquals(2, outcome.status());
        assertTrue(outcome.err().contains("usage: "), outcome.err());
    }

    @Test
    void cleanReadingsRejectsWorkersThatAreNotAnInteger() throws Exception {
        Outcome outcome = run(new CleanReadingsOp(), "pairs", "out", "--kanjidic", "k", "--jmdict", "j",
                "--sudachi-dict", "s", "--workers", "x");
        assertEquals(2, outcome.status());
        assertTrue(outcome.err().contains("usage: clean-readings"), outcome.err());
        assertTrue(outcome.err().contains("--workers"), outcome.err());
    }

    @Test
    void cleanReadingsRejectsLimitThatIsNotAnInteger() throws Exception {
        Outcome outcome = run(new CleanReadingsOp(), "pairs", "out", "--kanjidic", "k", "--jmdict", "j",
                "--sudachi-dict", "s", "--limit=1.5");
        assertEquals(2, outcome.status());
        assertTrue(outcome.err().contains("usage: clean-readings"), outcome.err());
    }
}
