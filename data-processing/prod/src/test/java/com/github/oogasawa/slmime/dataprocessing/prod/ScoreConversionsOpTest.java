package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The metrics table against values computed by hand. */
class ScoreConversionsOpTest {

    @TempDir Path dir;

    private static String reading(int length) {
        return "あ".repeat(length);
    }

    private static ScoreConversionsOp.Row row(int length, String target, String output) {
        return new ScoreConversionsOp.Row(reading(length), target, output, -1);
    }

    @Test
    void tableHasAllRowsAndEveryBand() {
        List<ScoreConversionsOp.Row> rows = List.of(
                row(5, "今日|は", "今日|は"),
                row(20, "ab|cd", "ab|ce"),
                row(20, "abc", "abcd"),
                row(30, "xy", "xy"));
        String table = ScoreConversionsOp.table("s", "test-A", rows, true);
        String[] lines = table.split("\n", -1);
        assertEquals(ScoreConversionsOp.HEADER, lines[0]);
        // all: 4 rows, 12 characters, 2 errors; 1 boundary error in 14 characters; 2 places, 2 clean sentences
        assertEquals("s\ttest-A\tstrict\t4\t12\t16.67\t50.0\t7.14\t\tall\t0.50\t50.0", lines[1]);
        // 20-29: ab|cd/ab|ce (1 error in 4) and abc/abcd (1 error in 3); 1 boundary error in 8; 1 place each
        assertEquals("s\ttest-A\tstrict\t2\t7\t28.57\t0.0\t12.50\t\t20-29\t1.00\t0.0", lines[2]);
        assertEquals("s\ttest-A\tstrict\t1\t2\t0.00\t100.0\t0.00\t\t30-39\t0.00\t100.0", lines[3]);
        assertEquals("s\ttest-A\tstrict\t0\t0\t\t\t\t\t40-49\t\t", lines[4]);
        assertEquals("s\ttest-A\tstrict\t0\t0\t\t\t\t\t50-59\t\t", lines[5]);
        assertEquals("s\ttest-A\tstrict\t0\t0\t\t\t\t\t60+\t\t", lines[6]);
        assertEquals(14, lines.length);
    }

    @Test
    void noBoundaryLeavesTheColumnEmpty() {
        String table = ScoreConversionsOp.table("mozc", "test-B", List.of(row(20, "abc", "abd")), false);
        assertEquals("mozc\ttest-B\tstrict\t1\t3\t33.33\t0.0\t\t\tall\t1.00\t0.0", table.split("\n")[1]);
    }

    @Test
    void readsTheAnswersOfTheEngine() throws Exception {
        Path reference = dir.resolve("selected.tsv");
        Path answers = dir.resolve("answers.jsonl");
        Path metrics = dir.resolve("metrics.tsv");
        Path dump = dir.resolve("hyp.tsv");
        Files.writeString(reference, "文脈\u001fきょうは\t今日|は\n", StandardCharsets.UTF_8);
        Files.writeString(answers, "{\"answer\":{\"segments\":[{\"reading\":\"きょう\",\"candidates\":[\"今日\",\"x\"]},"
                + "{\"reading\":\"は\",\"candidates\":[\"は\"]}]},\"ms\":4.5}\n", StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "s", "--benchmark", "test-A", "--reference",
            reference.toString(), "--answers", answers.toString(), "--output", metrics.toString(),
            "--hypotheses-out", dump.toString()});
        assertEquals("s\ttest-A\tstrict\t1\t3\t0.00\t100.0\t0.00\t4.50\tall\t0.00\t100.0",
                Files.readAllLines(metrics).get(1));
        assertEquals("文脈\u001fきょうは\t今日|は\n", Files.readString(dump));
    }

    @Test
    void readsTheOutputOfCompareSystems() throws Exception {
        Path reference = dir.resolve("plain.tsv");
        Path hyp = dir.resolve("mozc.tsv");
        Path metrics = dir.resolve("metrics.tsv");
        Files.writeString(reference, "きょうは\t今日は\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nきょうは\t今日は\t京は\t0.333333\n", StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "mozc", "--benchmark", "test-A", "--reference",
            reference.toString(), "--hypotheses", hyp.toString(), "--output", metrics.toString(), "--no-boundary"});
        assertEquals("mozc\ttest-A\tstrict\t1\t3\t66.67\t0.0\t\t\tall\t1.00\t0.0", Files.readAllLines(metrics).get(1));
    }

    @Test
    void fillsMsPerRowOfAnExternalSystemFromItsTimes() throws Exception {
        Path reference = dir.resolve("plain2.tsv");
        Path hyp = dir.resolve("anthy2.tsv");
        Path times = dir.resolve("times.txt");
        Path metrics = dir.resolve("metrics2.tsv");
        Files.writeString(reference, "きょうは\t今日は\nあした\t明日\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nきょうは\t今日は\t今日は\t0.0\nあした\t明日\t明日\t0.0\n",
                StandardCharsets.UTF_8);
        Files.writeString(times, "1.500\n2.500\n", StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "anthy", "--benchmark", "test-A", "--reference",
            reference.toString(), "--hypotheses", hyp.toString(), "--output", metrics.toString(), "--no-boundary",
            "--times", times.toString()});
        assertEquals("anthy\ttest-A\tstrict\t2\t5\t0.00\t100.0\t\t2.00\tall\t0.00\t100.0",
                Files.readAllLines(metrics).get(1));
    }

    @Test
    void leavesOutRowsWithAnEmptyReadingOrTarget() throws Exception {
        Path reference = dir.resolve("plain3.tsv");
        Path hyp = dir.resolve("mozc3.tsv");
        Path metrics = dir.resolve("metrics3.tsv");
        Files.writeString(reference, "きょうは\t今日は\n\t\nあした\t明日\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nきょうは\t今日は\t今日は\t0.0\nあした\t明日\t明日\t0.0\n",
                StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "mozc", "--benchmark", "test-A", "--reference",
            reference.toString(), "--hypotheses", hyp.toString(), "--output", metrics.toString(), "--no-boundary"});
        assertEquals("mozc\ttest-A\tstrict\t2\t5\t0.00\t100.0\t\t\tall\t0.00\t100.0",
                Files.readAllLines(metrics).get(1));
    }

    @Test
    void acceptsAReadingThatCompareSystemsStripped() throws Exception {
        Path reference = dir.resolve("plain.tsv");
        Path hyp = dir.resolve("anthy.tsv");
        Path metrics = dir.resolve("metrics.tsv");
        Files.writeString(reference, " あい\t愛\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nあい\t愛\t愛\t0.000000\n", StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "anthy", "--benchmark", "test-A", "--reference",
            reference.toString(), "--hypotheses", hyp.toString(), "--output", metrics.toString(), "--no-boundary"});
        assertEquals("anthy\ttest-A\tstrict\t1\t1\t0.00\t100.0\t\t\tall\t0.00\t100.0", Files.readAllLines(metrics).get(1));
    }

    @Test
    void looseScoringDoesNotCountNotationDifferences() {
        // 今日は / 今日わ: one place for the strict scoring; the hiragana-only difference after a kanji is okurigana-like
        List<ScoreConversionsOp.Row> rows = List.of(row(20, "今日|は", "今日|わ"), row(20, "漢字|を", "かんじ|を"),
                row(20, "3|個", "三|個"), row(20, "猫|が", "犬|が"));
        String[] lines = ScoreConversionsOp.table("s", "test-A", rows, true).split("\n", -1);
        assertEquals("s\ttest-A\tstrict\t4\t10\t60.00\t0.0\t7.14\t\tall\t1.00\t0.0", lines[1]);
        // loose: only 猫 / 犬 (different kanji) remains; the character rates are empty
        assertEquals("s\ttest-A\tloose\t4\t10\t\t75.0\t\t\tall\t0.25\t75.0", lines[7]);
        assertEquals("s\ttest-A\tloose\t4\t10\t\t75.0\t\t\t20-29\t0.25\t75.0", lines[8]);
    }

    @Test
    void theTimesFileMustHaveOneLinePerRow() throws Exception {
        Path reference = dir.resolve("plain3.tsv");
        Path hyp = dir.resolve("anthy3.tsv");
        Path metrics = dir.resolve("metrics3.tsv");
        Files.writeString(reference, "きょうは\t今日は\nあした\t明日\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nきょうは\t今日は\t今日は\t0.0\nあした\t明日\t明日\t0.0\n",
                StandardCharsets.UTF_8);
        for (String lines : List.of("1.500\n", "1.500\n2.500\n3.500\n")) {
            Path times = dir.resolve("times" + lines.length() + ".txt");
            Files.writeString(times, lines, StandardCharsets.UTF_8);
            assertThrows(IllegalStateException.class, () -> new ScoreConversionsOp().run(new String[] {"--system",
                "anthy", "--benchmark", "test-A", "--reference", reference.toString(), "--hypotheses", hyp.toString(),
                "--output", metrics.toString(), "--no-boundary", "--times", times.toString()}));
        }
    }

    @Test
    void acceptsAReadingWithANoBreakSpaceThatCompareSystemsStripped() throws Exception {
        Path reference = dir.resolve("nbsp.tsv");
        Path hyp = dir.resolve("nbsp-anthy.tsv");
        Path metrics = dir.resolve("nbsp-metrics.tsv");
        Files.writeString(reference, "\u00A0あい\u0085\t愛\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nあい\t愛\t愛\t0.000000\n", StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "anthy", "--benchmark", "test-A", "--reference",
            reference.toString(), "--hypotheses", hyp.toString(), "--output", metrics.toString(), "--no-boundary"});
        assertEquals("anthy\ttest-A\tstrict\t1\t1\t0.00\t100.0\t\t\tall\t0.00\t100.0", Files.readAllLines(metrics).get(1));
    }

    @Test
    void leavesOutARowWhoseReadingIsOnlyANoBreakSpace() throws Exception {
        Path reference = dir.resolve("nbsp-only.tsv");
        Path hyp = dir.resolve("nbsp-only-mozc.tsv");
        Path metrics = dir.resolve("nbsp-only-metrics.tsv");
        Files.writeString(reference, "\u00A0\t愛\nあい\t愛\n", StandardCharsets.UTF_8);
        Files.writeString(hyp, "kana\tref\thyp\tcer\nあい\t愛\t愛\t0.000000\n", StandardCharsets.UTF_8);
        new ScoreConversionsOp().run(new String[] {"--system", "mozc", "--benchmark", "test-A", "--reference",
            reference.toString(), "--hypotheses", hyp.toString(), "--output", metrics.toString(), "--no-boundary"});
        assertEquals("mozc\ttest-A\tstrict\t1\t1\t0.00\t100.0\t\t\tall\t0.00\t100.0", Files.readAllLines(metrics).get(1));
    }
}
