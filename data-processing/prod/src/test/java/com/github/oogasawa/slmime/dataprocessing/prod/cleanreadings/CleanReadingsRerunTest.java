package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks what a stopped or repeated run leaves behind: the cleaned chunk is written under its final name only when
 * it is complete, and a rerun keeps the change log of the earlier runs without logging a chunk twice.
 */
class CleanReadingsRerunTest {

    /**
     * Cleans the given chunks into {@code out}, with the change log at {@code changes}.
     *
     * @param inputs  the pairs files
     * @param out     the output directory
     * @param changes the change log
     * @throws Exception if the run fails
     */
    private static void clean(List<Path> inputs, Path out, Path changes) throws Exception {
        CleanReadingsOp.execute(inputs, out, changes, CheckerTest.resource("kanjidic2-mini.xml.gz"),
                CheckerTest.resource("jmdict-mini.tsv"), 1, 0, CleanReadingsOpTest::stub,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    }

    /**
     * Reads the lines of a file in sorted order.
     *
     * @param file the file
     * @return the sorted lines
     * @throws Exception if the file cannot be read
     */
    private static List<String> sortedLines(Path file) throws Exception {
        List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        Collections.sort(lines);
        return lines;
    }

    @Test
    void aFailedRunLeavesNoFileUnderTheFinalName(@TempDir Path tmp) throws Exception {
        Path in = tmp.resolve("wiki_0000001_pairs.tsv");
        Files.writeString(in, "hiragana\tkanji\tpage\tsource\nかいさ\t会社\t1\twiki_a\n");
        Path out = tmp.resolve("wiki_0000001_fixed.tsv");
        ReadingCleaner cleaner = new ReadingCleaner(
                Checker.loadReadings(CheckerTest.resource("kanjidic2-mini.xml.gz")),
                Checker.loadWords(CheckerTest.resource("jmdict-mini.tsv")), sentence -> {
                    throw new IllegalArgumentException("the process stops here");
                });
        assertThrows(IllegalArgumentException.class, () -> cleaner.cleanFile(in, out, in.getFileName().toString()));
        assertFalse(Files.exists(out), "a partial file is under the final name");
    }

    @Test
    void aRerunKeepsTheLogOfTheEarlierRunAndLogsAChunkOnce(@TempDir Path tmp) throws Exception {
        Path pairs = CheckerTest.resource("pairs-in");
        Path first = pairs.resolve("wiki_0000001_pairs.tsv");
        Path second = pairs.resolve("wiki_0000002_pairs.tsv");
        Path changes = tmp.resolve("changes.tsv");
        clean(List.of(first, second), tmp.resolve("out1"), changes);
        List<String> afterFirstRun = sortedLines(changes);
        assertTrue(afterFirstRun.stream().anyMatch(l -> l.startsWith("wiki_0000002_pairs.tsv\t")));
        assertTrue(afterFirstRun.stream().anyMatch(l -> l.startsWith("wiki_0000001_pairs.tsv\t")));

        // The second chunk was fixed by the first run; this run fixes the first chunk again and nothing else.
        clean(List.of(first), tmp.resolve("out2"), changes);
        assertEquals(afterFirstRun, sortedLines(changes));
        assertTrue(Files.readString(changes).contains("wiki_0000002_pairs.tsv"));
    }
}
