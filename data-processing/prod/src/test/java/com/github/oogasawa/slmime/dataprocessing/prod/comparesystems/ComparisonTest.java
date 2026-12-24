package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** compare_systems.py and compare_cut.py with the fake engines; expected files were written by the Python programs. */
class ComparisonTest {

    @Test void systemsWithOutputFile(@TempDir Path dir) throws IOException {
        Res.Out out = new Res.Out();
        Res.Out err = new Res.Out();
        Path tsv = dir.resolve("o.tsv");
        int rc = Comparison.systems(new String[] {Res.str("systems.test.tsv"), Res.str("systems.model.tsv"), tsv.toString()},
                Res.table("fake-mozc.tsv"), Res.table("fake-anthy.tsv"), out.stream, err.stream);
        assertEquals(0, rc);
        assertArrayEquals(Res.bytes("systems.expected.out"), out.text().getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(Res.bytes("systems.expected.tsv"), Files.readAllBytes(tsv));
    }

    @Test void systemsWithoutOutputFile() throws IOException {
        Res.Out out = new Res.Out();
        Comparison.systems(new String[] {Res.str("systems.test.tsv"), Res.str("systems.model.tsv")},
                Res.table("fake-mozc.tsv"), Res.table("fake-anthy.tsv"), out.stream, new Res.Out().stream);
        assertArrayEquals(Res.bytes("systems.expected-nofile.out"), out.text().getBytes(StandardCharsets.UTF_8));
    }

    @Test void cutWithSourceAndReadingKeys(@TempDir Path dir) throws IOException {
        Res.Out out = new Res.Out();
        Path tsv = dir.resolve("c.tsv");
        Comparison.cut(new String[] {Res.str("cut.with_context.tsv"), tsv.toString(), "A=" + Res.str("cut.a.tsv"),
                "B=" + Res.str("cut.b.tsv") + ":reading"},
                Res.table("fake-mozc.tsv"), Res.table("fake-anthy.tsv"), out.stream, new Res.Out().stream);
        assertArrayEquals(Res.bytes("cut.expected.out"), out.text().getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(Res.bytes("cut.expected.tsv"), Files.readAllBytes(tsv));
    }

    @Test void cutWithEmptyContextKey(@TempDir Path dir) throws IOException {
        Res.Out out = new Res.Out();
        Path tsv = dir.resolve("c.tsv");
        Comparison.cut(new String[] {Res.str("cut.with_context.tsv"), tsv.toString(), "C=" + Res.str("cut.c.tsv") + ":empty"},
                Res.table("fake-mozc.tsv"), Res.table("fake-anthy.tsv"), out.stream, new Res.Out().stream);
        assertArrayEquals(Res.bytes("cut2.expected.out"), out.text().getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(Res.bytes("cut2.expected.tsv"), Files.readAllBytes(tsv));
    }

    /** Python raises ZeroDivisionError when a group has no characters (here: no row is left). */
    @Test void emptyGroupIsAnError(@TempDir Path dir) {
        Res.Out out = new Res.Out();
        assertThrows(ArithmeticException.class, () -> Comparison.cut(new String[] {Res.str("cut.with_context.tsv"),
                dir.resolve("x.tsv").toString(), "Z=" + Res.str("cut.b.tsv")},
                Res.table("fake-mozc.tsv"), Res.table("fake-anthy.tsv"), out.stream, new Res.Out().stream));
    }

    /** Two models of one name would share one output slot, so every row would be left out. */
    @Test void twoModelsWithTheSameNameAreRejectedAtTheStart(@TempDir Path dir) {
        Res.Out out = new Res.Out();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Comparison.cut(
                new String[] {Res.str("cut.with_context.tsv"), dir.resolve("x.tsv").toString(),
                    "A=" + Res.str("cut.a.tsv"), "A=" + Res.str("cut.b.tsv") + ":reading"},
                Res.table("fake-mozc.tsv"), Res.table("fake-anthy.tsv"), out.stream, new Res.Out().stream));
        assertTrue(e.getMessage().contains("A"), e.getMessage());
        assertEquals("", out.text());
    }
}
