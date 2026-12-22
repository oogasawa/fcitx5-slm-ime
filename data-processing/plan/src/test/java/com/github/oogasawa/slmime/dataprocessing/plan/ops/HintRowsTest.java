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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks {@link HintRows} against rows made by {@code prep/add_hints.py} from the same tables: each expected row
 * below is the output of that program.
 */
class HintRowsTest {

    private static final String SEP = "\u001f";

    private static final Map<String, List<String>> WORDS =
            Map.of("かんせいこんすい", List.of("肝性昏睡"), "よしのや", List.of("吉野家"), "いでんけん", List.of("遺伝研"));

    private static final Map<String, List<String>> HOMOPHONES = Map.of(
            "いでんけん", List.of("遺伝研", "遺伝兼"), "かんせいこんすい", List.of("肝性昏睡", "乾性昏睡"));

    private static HintRows rows(int shortest, int maxLen) {
        return new HintRows(WORDS, shortest, 4, maxLen, 0);
    }

    @Test
    void rowWithDictionaryWordGetsItAsAHint() {
        assertEquals("かんせいこんすい=肝性昏睡" + SEP + "ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡\n",
                rows(6, 192).convertTrainingLine("ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡"));
    }

    @Test
    void rowWithoutDictionaryWordKeepsItsForm() {
        assertEquals("あいう" + SEP + "えお\tあいう|えお\n",
                rows(6, 192).convertTrainingLine("あいう" + SEP + "えお\tあいう|えお"));
    }

    @Test
    void rowThatTheHintsMakeTooLongKeepsItsForm() {
        String line = "ここここここここここここここここここここ" + SEP + "かんせいこんすい\tx";
        assertEquals(line + "\n", rows(6, 20).convertLine(line));
    }

    @Test
    void noHintLikeAUserChoiceIsEverMade() {
        String line = SEP + "かんじをかく\t漢字を|書く";
        assertEquals(line + "\n", rows(6, 192).convertTrainingLine(line));
        assertEquals(line + "\n", rows(6, 192).convertLine(line));
        String hinted = rows(6, 192).convertTrainingLine("ここは" + SEP + "かんせいこんすい\tここは|肝性昏睡");
        assertFalse(hinted.contains("~"));
    }

    @Test
    void rowWithoutTabIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> rows(6, 192).convertLine("no tab"));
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
        HintRows.Counts counts = rows(6, 192).convertFile(source, out, true, 3);
        assertEquals(expected.toString(), Files.readString(out, StandardCharsets.UTF_8));
        assertEquals(new HintRows.Counts(10_000, 3_334), counts);
    }

    @Test
    void rowGetsOnlyTheHintsThatTheAnswerHas() {
        HintRows rows = HintRows.answerAware(HOMOPHONES, 5, 10, 192, 0);
        assertEquals("いでんけん=遺伝研" + SEP + "ここは" + SEP + "いでんけん\tここは|遺伝研\n",
                rows.convertTrainingLine("ここは" + SEP + "いでんけん\tここは|遺伝研"));
        assertEquals("ここは" + SEP + "いでんけん\tここは|いでん研\n",
                rows.convertTrainingLine("ここは" + SEP + "いでんけん\tここは|いでん研"));
        assertEquals("ここは" + SEP + "いでんけん\tここは|いでんけん\n",
                rows.convertTrainingLine("ここは" + SEP + "いでんけん\tここは|いでんけん"));
    }

    @Test
    void aboutOneTenthOfTheHintedRowsGetOneWrongHintThatTheAnswerDoesNotHave() {
        HintRows rows = HintRows.answerAware(WORDS, 5, 10, 192, 10);
        int wrong = 0;
        for (int i = 0; i < 5_000; i++) {
            String answer = "文" + i + "遺伝研と完成";
            String converted = rows.convertTrainingLine(
                    "文" + i + SEP + "いでんけんとかんせいこんすい\t文" + i + "|遺伝研|と|完成");
            List<String> hints = List.of(converted.substring(0, converted.indexOf(SEP)).split(" "));
            assertTrue(hints.contains("いでんけん=遺伝研"), converted);
            for (String hint : hints) {
                String word = hint.substring(hint.indexOf('=') + 1);
                if (!answer.contains(word)) {
                    assertEquals("かんせいこんすい=肝性昏睡", hint);
                    assertEquals(2, hints.size());
                    wrong++;
                }
            }
        }
        assertTrue(wrong > 400 && wrong < 600, "wrong hints: " + wrong);
    }

    @Test
    void wrongHintStaysWithinTheMostHints() {
        HintRows rows = HintRows.answerAware(WORDS, 5, 1, 192, 100);
        String converted = rows.convertTrainingLine(SEP + "いでんけんとかんせいこんすい\t遺伝研|と|完成");
        assertEquals(1, converted.substring(0, converted.indexOf(SEP)).split(" ").length, converted);
    }

    @Test
    void readingOfFiveKanaGetsAHint() {
        assertEquals("いでんけん=遺伝研" + SEP + SEP + "いでんけん\t遺伝研\n",
                rows(5, 192).convertTrainingLine(SEP + "いでんけん\t遺伝研"));
        assertEquals(SEP + "いでんけん\t遺伝研\n", rows(6, 192).convertTrainingLine(SEP + "いでんけん\t遺伝研"));
    }

    @Test
    void pythonRandomGivesTheNumbersOfPython() {
        // random.Random(12345): random() = 0.41661987254534116; Random(0).randint(1, 2) = 2
        assertEquals(0.41661987254534116, new PythonRandom(12345).random());
        assertEquals(2, new PythonRandom(0).randInt(1, 2));
    }
}
