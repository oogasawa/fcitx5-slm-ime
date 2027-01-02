package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Tests of {@link ApplyAnswers}. */
class ApplyAnswersTest {

    private static final String HEADER = "hiragana\tkanji\tpage\tsource";

    private static final String TABLE_HEADER = "row\tbunsetsu\tpart\t1 gemma\t2 qwen\tanswer\treading\tsentence";

    private static final List<String> OLD = List.of(HEADER,
            "ア|にほんの|かたの\t亜|日本の|形の\t1\tc.tsv",
            "けいの|\"A\" は\t形の|\"A\" は\t1\tc.tsv");

    private static final List<String> GIVEN = List.of(HEADER,
            "あ|にほんの|かたの\t亜|日本の|形の\t1\tc.tsv",
            "けいの|\"A\" は\t形の|\"A\" は\t1\tc.tsv");

    @TempDir
    Path dir;

    private Path file(String name, List<String> lines) throws IOException {
        return Files.write(dir.resolve(name), lines, StandardCharsets.UTF_8);
    }

    private int run(List<String> table, List<String> eval) throws IOException {
        return ApplyAnswers.run(new String[] {file("table", table).toString(), file("old", OLD).toString(),
            file("given", GIVEN).toString(), dir.resolve("out").toString(), file("eval", eval).toString(),
            dir.resolve("out-eval").toString()});
    }

    @Test
    void putsTheChosenReadingsAndKeepsEverythingElse() throws IOException {
        List<String> table = List.of(TABLE_HEADER,
                "1\t2-3\t日本の|形の\tにほんの|かたの\tにっぽんの|かたちの\t2\t\tx",
                "2\t1\t形の\tけいの\tかたの\t0\tかたちの\tx",
                "2\t2\t\"\"\"A\"\" は\"\t\"\"\"A\"\" は\"\t\"\"\"えー\"\" は\"\t2\t\tx");
        List<String> eval = List.of("亜\u001fにほんのかたの\t日本の|形の", "形の\u001f\"A\" は\t\"A\" は");

        assertEquals(0, run(table, eval));

        assertEquals(List.of(HEADER, "あ|にっぽんの|かたちの\t亜|日本の|形の\t1\tc.tsv",
                "かたちの|\"えー\" は\t形の|\"A\" は\t1\tc.tsv"), Files.readAllLines(dir.resolve("out")));
        assertEquals(List.of("亜\u001fにっぽんのかたちの\t日本の|形の", "形の\u001f\"えー\" は\t\"A\" は"),
                Files.readAllLines(dir.resolve("out-eval")));
    }

    @Test
    void matchesALineWhoseKatakanaWasWrittenInHiragana() throws IOException {
        assertEquals(0, run(List.of(TABLE_HEADER), List.of("\u001fあにほんの\t亜|日本の")));

        assertEquals(List.of("\u001fあにほんの\t亜|日本の"), Files.readAllLines(dir.resolve("out-eval")));
    }

    @Test
    void listsALineThatMatchesNothing() throws IOException {
        List<String> eval = List.of("ない\u001fにほんのかたの\t日本の|形の");

        assertEquals(1, run(List.of(TABLE_HEADER), eval));

        assertEquals(eval, Files.readAllLines(dir.resolve("out-eval")));
    }

    @Test
    void refusesARowOfTheTableThatIsNotAtItsPlace() throws IOException {
        List<String> table = List.of(TABLE_HEADER, "1\t1\t日本の\tにほんの\tにっぽんの\t2\t\tx");

        assertEquals(2, run(table, List.of()));

        assertFalse(Files.exists(dir.resolve("out")));
    }

    @Test
    void refusesTwoAnswersForOneBunsetsu() {
        var sentences = ApplyAnswers.sentences(OLD, GIVEN);
        String row = "1\t1\t亜\tあ\tつ\t2\t\tx";

        assertThrows(IllegalArgumentException.class, () -> ApplyAnswers.apply(List.of(row, row), sentences));
    }

    @Test
    void usesTheOrderToChooseTheRowAndListsLinesThatStayUnclear() {
        List<String> old = List.of(HEADER, "ある\t有る\t1\tc", "ある\t有る\t1\tc");
        var sentences = ApplyAnswers.sentences(old, old);
        sentences.get(1).newReading()[0] = "あーる";

        var both = ApplyAnswers.align(List.of("\u001fある\t有る", "\u001fある\t有る"), sentences);
        var one = ApplyAnswers.align(List.of("\u001fある\t有る"), sentences);

        assertEquals(List.of("\u001fある\t有る", "\u001fあーる\t有る"), both.lines());
        assertEquals(0, both.problems().size());
        assertEquals(1, one.problems().size());
    }
}
