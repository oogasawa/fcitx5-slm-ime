package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HintCompatibilityTest {

    private static final String SEP = "\u001f";

    @TempDir
    Path dir;

    private Path write(String name, String... lines) throws IOException {
        Path file = dir.resolve(name);
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void onlyTheRowsWhoseOutputsDifferAreCountedAndScored() throws IOException {
        // The row with an empty target is left out for every system, as score-conversions does
        Path selected = write("selected.tsv",
                "x" + SEP + "きょうはあめ\t今日は|雨",
                "x" + SEP + "あいう\t",
                "x" + SEP + "かんじをかく\t漢字を|書く",
                "x" + SEP + "いいかんじ\tいい|感じ");
        Path from = write("from.tsv",
                "x" + SEP + "きょうはあめ\t今日は|雨",
                "x" + SEP + "かんじをかく\t感じを|書く",
                "x" + SEP + "いいかんじ\tいい|感じ");
        Path to = write("to.tsv",
                "x" + SEP + "きょうはあめ\t今日は|雨",
                "x" + SEP + "かんじをかく\t漢字を|書く",
                "x" + SEP + "いいかんじ\tいい|漢字");
        HintCompatibility.Changed changed = HintCompatibility.compare("test-A", "a", "b", selected, from, to);
        assertEquals(3, changed.rows());
        assertEquals(2, changed.changed());
        // the first variant is right on the changed row 3 (いい感じ), the second on row 2 (漢字を書く)
        assertEquals(1, changed.strictFrom());
        assertEquals(1, changed.strictTo());
        assertEquals(2, changed.examples().size());
        assertEquals("test-A\ta\tb\tかんじをかく\t漢字を|書く\t感じを|書く\t漢字を|書く", changed.examples().get(0));
    }

    @Test
    void unscoredRowsOfAnEarlierRunAreDropped() throws IOException {
        Path selected = write("selected.tsv", "x" + SEP + "あ\tア", "x" + SEP + "い\t", "x" + SEP + "う\tウ");
        Path earlier = write("earlier.tsv", "x" + SEP + "あ\tア", "x" + SEP + "い\tイ", "x" + SEP + "う\tう");
        Path to = write("to.tsv", "x" + SEP + "あ\tア", "x" + SEP + "う\tウ");
        HintCompatibility.Changed changed = HintCompatibility.compare("test-A", "a", "b", selected, earlier, to);
        assertEquals(2, changed.rows());
        assertEquals(1, changed.changed());
        assertEquals(1, changed.strictTo());
    }

    @Test
    void filesThatDoNotBelongTogetherAreRefused() throws IOException {
        Path selected = write("selected.tsv", "x" + SEP + "あ\tア");
        Path from = write("from.tsv", "x" + SEP + "あ\tア");
        Path to = write("to.tsv", "x" + SEP + "あ\tア", "x" + SEP + "い\tイ");
        assertThrows(IOException.class, () -> HintCompatibility.compare("test-A", "a", "b", selected, from, to));
    }

    @Test
    void theTablesAreWritten() throws IOException {
        HintCompatibility.Changed changed = new HintCompatibility.Changed("test-B", "a", "b", 200, 5, 1, 3, 2, 4,
                List.of("test-B\ta\tb\tよみ\t正\t誤\t正"));
        Path table = dir.resolve("changed.tsv");
        Path examples = dir.resolve("examples.tsv");
        HintCompatibility.writeChanges(List.of(changed), table, examples);
        List<String> lines = Files.readAllLines(table, StandardCharsets.UTF_8);
        assertEquals(HintCompatibility.CHANGED_HEADER, lines.get(0));
        assertEquals("test-B\ta\tb\t200\t5\t2.50\t1\t3\t2\t4", lines.get(1));
        assertTrue(Files.readString(examples, StandardCharsets.UTF_8).contains("よみ\t正\t誤\t正"));
    }
}
