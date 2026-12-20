package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks {@link HintRows} against rows made by {@code prep/add_hints.py} from the same tables: each expected row
 * below is the output of that program.
 */
class HintRowsTest {

    private static final String SEP = "\u001f";

    private static final Map<String, List<String>> WORDS =
            Map.of("かんせいこんすい", List.of("肝性昏睡"), "よしのや", List.of("吉野家"));

    private static final Map<String, List<HintRows.HistoryWord>> HISTORY = Map.of(
            "かんじ", List.of(new HintRows.HistoryWord("漢字", "E1"), new HintRows.HistoryWord("感じ", "E2")),
            "かく", List.of(new HintRows.HistoryWord("書く", "E3"), new HintRows.HistoryWord("描く", "E4")));

    private static HintRows rows(int shortest, int maxLen, int historyPercent) {
        return new HintRows(WORDS, shortest, 4, maxLen, 0, historyPercent == 0 ? Map.of() : HISTORY, historyPercent);
    }

    @Test
    void rowWithDictionaryWordGetsItAsAHint() {
        assertEquals("かんせいこんすい=肝性昏睡" + SEP + "ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡\n",
                rows(6, 192, 0).convertTrainingLine("ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡"));
    }

    @Test
    void rowWithoutDictionaryWordKeepsItsForm() {
        assertEquals("あいう" + SEP + "えお\tあいう|えお\n",
                rows(6, 192, 0).convertTrainingLine("あいう" + SEP + "えお\tあいう|えお"));
    }

    @Test
    void rowThatTheHintsMakeTooLongKeepsItsForm() {
        String line = "ここここここここここここここここここここ" + SEP + "かんせいこんすい\tx";
        assertEquals(line + "\n", rows(6, 20, 0).convertLine(line));
    }

    @Test
    void historyHintIsGivenToTheTrainingRowOnly() {
        String line = SEP + "かんじをかく\t漢字を|書く";
        assertEquals("かんじをかく~漢字を描く" + SEP + SEP + "かんじをかく\t漢字を|書く\n",
                rows(6, 192, 100).convertTrainingLine(line));
        assertEquals(line + "\n", rows(6, 192, 100).convertLine(line));
    }

    @Test
    void rowWithoutTabIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> rows(6, 192, 0).convertLine("no tab"));
    }

    @Test
    void fileIsConvertedInTheOrderOfItsRowsAndCounted(@TempDir Path dir) throws IOException {
        StringBuilder in = new StringBuilder();
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < 10_000; i++) {
            String plain = "あいう" + SEP + "えお\tあいう|えお";
            String hinted = "ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡";
            in.append(i % 3 == 0 ? hinted : plain).append('\n');
            expected.append(i % 3 == 0
                    ? "かんせいこんすい=肝性昏睡" + SEP + "ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡\n"
                    : plain + "\n");
        }
        Path source = dir.resolve("in.tsv");
        Path out = dir.resolve("out.tsv");
        Files.writeString(source, in.toString(), StandardCharsets.UTF_8);
        HintRows.Counts counts = rows(6, 192, 0).convertFile(source, out, true, 3);
        assertEquals(expected.toString(), Files.readString(out, StandardCharsets.UTF_8));
        assertEquals(new HintRows.Counts(10_000, 3_334, 0), counts);
    }

    @Test
    void pythonRandomGivesTheNumbersOfPython() {
        // random.Random(12345): random() = 0.41661987254534116; Random(0).randint(1, 2) = 2
        assertEquals(0.41661987254534116, new PythonRandom(12345).random());
        assertEquals(2, new PythonRandom(0).randInt(1, 2));
    }
}
