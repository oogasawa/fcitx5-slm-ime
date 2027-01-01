package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link CompareReadings}. */
class CompareReadingsTest {

    @TempDir
    Path dir;

    @Test
    void katakanaMarksAndSpacesDoNotMakeReadingsDiffer() {
        assertTrue(CompareReadings.allSame(List.of("アルファベットを|ふくしょう", "あるふぁべっとを ふくしょう")));
    }

    @Test
    void anEmptyReadingDiffersFromEveryReading() {
        assertFalse(CompareReadings.allSame(List.of("", "")));
        assertFalse(CompareReadings.allSame(List.of("あ", "")));
    }

    @Test
    void theDifferencesAreTheBunsetsuWhoseReadingsDiffer() {
        assertEquals("今日は(きょうは/こんにちは)",
                CompareReadings.differences("今日は|晴れ", List.of("きょうは|はれ", "こんにちは|ハレ")));
        assertEquals("whole", CompareReadings.differences("今日は|晴れ", List.of("きょうは|はれ", "きょうははれ")));
    }

    @Test
    void onlyTheRowsWhoseReadingsDifferAreWrittenWithTheirNumbers() throws IOException {
        Path a = dir.resolve("a.tsv");
        Files.write(a, List.of("hiragana\tkanji\tpage\tsource", "きょうは|はれ\t今日は|晴れ\t1\tw", "あめ\t雨\t1\tw"),
                StandardCharsets.UTF_8);
        Path parts = dir.resolve("parts");
        Files.createDirectories(parts);
        Files.write(parts.resolve("part_00000_pairs.tsv"),
                List.of("hiragana\tkanji\tpage\tsource", "こんにちは|はれ\t今日は|晴れ\t1\tw"), StandardCharsets.UTF_8);
        Files.write(parts.resolve("part_00001_pairs.tsv"),
                List.of("hiragana\tkanji\tpage\tsource", "アメ\t雨\t1\tw\tskip"), StandardCharsets.UTF_8);
        Path out = dir.resolve("to-check.tsv");
        assertEquals(0, CompareReadings.run(new String[] {out.toString(), "x=" + a, "y=" + parts}));
        assertEquals(List.of("row\ttext\tx\ty\tdifferences\tcorrect",
                "1\t今日は|晴れ\tきょうは|はれ\tこんにちは|はれ\t今日は(きょうは/こんにちは)\t"),
                Files.readAllLines(out));
    }

    @Test
    void inputsWithAnotherTextAreRefused() throws IOException {
        Path a = dir.resolve("a.tsv");
        Path b = dir.resolve("b.tsv");
        Files.write(a, List.of("h\tk", "あめ\t雨"), StandardCharsets.UTF_8);
        Files.write(b, List.of("h\tk", "あめ\t飴"), StandardCharsets.UTF_8);
        assertEquals(2, CompareReadings.run(new String[] {dir.resolve("o.tsv").toString(), "x=" + a, "y=" + b}));
    }
}
