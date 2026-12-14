package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The main() of eval_anthy.py / eval_mozc.py with the fake Anthy table. */
class EvalTsvTest {

    private static String run(String[] args, String shownName, Comparison.Converter c) throws IOException {
        Res.Out out = new Res.Out();
        EvalTsv.Options o = EvalTsv.parse(args, false);
        int rc = EvalTsv.evaluate(o, c::convert, out.stream, new Res.Out().stream, () -> { });
        assertEquals(0, rc);
        return shownName == null ? out.text() : out.text().replace(o.output, shownName);
    }

    @Test void fullRunWritesPythonBytes(@TempDir Path dir) throws IOException {
        Path tsv = dir.resolve("o.tsv");
        String text = run(new String[] {Res.str("eval.tsv"), "--output", tsv.toString()}, "eval-anthy.expected.tsv",
                Res.table("fake-anthy.tsv"));
        assertArrayEquals(Res.bytes("eval-anthy.expected.out"), text.getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(Res.bytes("eval-anthy.expected.tsv"), Files.readAllBytes(tsv));
    }

    @Test void limitWithEqualsSign() throws IOException {
        String text = run(new String[] {Res.str("eval.tsv"), "--limit=3"}, null, Res.table("fake-anthy.tsv"));
        assertArrayEquals(Res.bytes("eval-anthy-limit.expected.out"), text.getBytes(StandardCharsets.UTF_8));
    }

    @Test void noSamplesIsAnError(@TempDir Path dir) throws IOException {
        Path empty = dir.resolve("e.tsv");
        Files.writeString(empty, "no tab here\n");
        Res.Out out = new Res.Out();
        Res.Out err = new Res.Out();
        int rc = EvalTsv.evaluate(EvalTsv.parse(new String[] {empty.toString()}, false), k -> k, out.stream, err.stream, () -> { });
        assertEquals(1, rc);
        assertEquals("No samples found.\n", err.text());
        assertEquals("", out.text());
    }
}
