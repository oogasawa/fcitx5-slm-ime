package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs select_pages on generated pairs and chunks (with CRLF files, skip rows, full-width spaces, rows with different
 * numbers of bunsetsu) and compares the two output files and the summary with what the Python program wrote.
 */
class SelectPagesTest {

    @Test
    void outputsAreThoseOfPython(@TempDir Path tmp) throws IOException {
        Path in = TestFiles.resource("select_in");
        Path out = Files.createDirectories(tmp.resolve("out"));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        new SelectPages(in.resolve("sim/pairs"), in.resolve("newfw"),
                List.of(in.resolve("run_u1/pairs"), in.resolve("run_u12/clean2")), out,
                new PrintStream(stdout, true, StandardCharsets.UTF_8)).run(3);
        Path expected = TestFiles.resource("select_expected");
        for (String name : List.of("select_P.json", "select_pages.tsv")) {
            assertArrayEquals(Files.readAllBytes(expected.resolve(name)), Files.readAllBytes(out.resolve(name)), name);
        }
        assertEquals(Files.readString(expected.resolve("stdout.txt")), stdout.toString(StandardCharsets.UTF_8));
    }

    @Test
    void aMissingDirectoryOfOldPairsIsAnErrorNotAnEmptyChoice(@TempDir Path tmp) throws IOException {
        Path out = Files.createDirectories(tmp.resolve("out"));
        SelectPages pages = new SelectPages(tmp.resolve("no-such-sim-pairs"), tmp.resolve("no-new-chunks"), List.of(),
                out, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThrows(IOException.class, () -> pages.run(1));
        assertFalse(Files.exists(out.resolve("select_pages.tsv")));
    }

    @Test
    void aRowWithFewerReadingsThanKanjiBunsetsuIsCountedNotFatal(@TempDir Path tmp) throws IOException {
        Path pairs = Files.createDirectories(tmp.resolve("pairs"));
        // the reading has 2 bunsetsu and the kanji 3: the cut covers all 3, which is more than the reading has
        Files.writeString(pairs.resolve("fw_0000000_pairs.tsv"), "hiragana\tkanji\tpage\n"
                + "あ|い\t亜|意|宇\t1\n", StandardCharsets.UTF_8);
        Path out = Files.createDirectories(tmp.resolve("out"));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        new SelectPages(pairs, tmp.resolve("no-new-chunks"), List.of(), out,
                new PrintStream(stdout, true, StandardCharsets.UTF_8)).run(1);
        assertTrue(Files.exists(out.resolve("select_P.json")));
    }
}
