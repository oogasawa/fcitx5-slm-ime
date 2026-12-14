package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The whole table against the output of eval/accuracy_by_length.py on the same input. */
class AccuracyByLengthOpTest {

    @TempDir Path dir;

    private String res(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/accuracy-by-length/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private String run(String... extra) throws Exception {
        Path in = dir.resolve("in.tsv");
        Files.writeString(in, res("per-sentence.tsv"), StandardCharsets.UTF_8);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        String[] args = new String[1 + extra.length];
        args[0] = in.toString();
        System.arraycopy(extra, 0, args, 1, extra.length);
        try (PrintStream ps = new PrintStream(bos, false, StandardCharsets.UTF_8)) {
            new AccuracyByLengthOp().run(args, ps);
        }
        return bos.toString(StandardCharsets.UTF_8);
    }

    @Test
    void sameAsPython() throws Exception {
        assertEquals(res("expected.txt"), run());
    }

    @Test
    void sameAsPythonFolded() throws Exception {
        assertEquals(res("expected-fold.txt"), run("--fold"));
    }

    @Test
    void roundingIsHalfEvenOnTheExactValue() {
        assertEquals("0.12", AccuracyByLengthOp.fixed(0.125, 2));
        assertEquals("0.38", AccuracyByLengthOp.fixed(0.375, 2));
        assertEquals("2.7", AccuracyByLengthOp.fixed(2.675, 1));
        assertEquals("2.67", AccuracyByLengthOp.fixed(2.675, 2));
    }
}
