package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    void everyBunsetsuWhoseReadingsDifferIsOnePlace() {
        assertEquals(List.of("1\t今日は\tきょうは\tこんにちは\tきょうは\t\t\t【今日は】良く晴れ",
                "3\t晴れ\tはれ\tはれ\tばれ\t\t\t今日は良く【晴れ】"),
                CompareReadings.places("今日は|良く|晴れ",
                        List.of("きょうは|よく|はれ", "こんにちは|よく|ハレ", "きょうは|ヨク|ばれ")));
    }

    @Test
    void inASentenceWithAnEmptyReadingEveryBunsetsuIsInAPlace() {
        assertEquals(List.of("1-3\t今日は|良く|晴れ\t\tきょうは|よく|はれ\tきょうは|よく|はれ\t\t\t【今日は良く晴れ】"),
                CompareReadings.places("今日は|良く|晴れ", List.of("", "きょうは|よく|はれ", "きょうは|よく|ハレ")));
        assertEquals(List.of("1\t今日は\t\tきょうは\tこんにちは\t\t\t【今日は】良く晴れ",
                "2-3\t良く|晴れ\t\tよく|はれ\tよく|はれ\t\t\t今日は【良く晴れ】"),
                CompareReadings.places("今日は|良く|晴れ", List.of("", "きょうは|よく|はれ", "こんにちは|よく|はれ")));
    }

    @Test
    void aValueWithADoubleQuoteIsQuoted() {
        assertEquals(List.of("1\t\"\"\"3\"\"の\"\t\"\"\"3\"\"の\"\t\"\"\"3\"\"が\"\t\t\t\"【\"\"3\"\"の】形\""),
                CompareReadings.places("\"3\"の|形", List.of("\"3\"の|かた", "\"3\"が|かた")));
    }

    @Test
    void aReadingCutInAnotherWayIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> CompareReadings.places("今日は|晴れ", List.of("きょうは|はれ", "こんにちははれ")));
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
        assertEquals(List.of("row\tbunsetsu\tpart\t1 x\t2 y\tanswer\treading\tsentence",
                "1\t1\t今日は\tきょうは\tこんにちは\t\t\t【今日は】晴れ"),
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
