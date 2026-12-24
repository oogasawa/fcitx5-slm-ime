package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SampleByLengthOpTest {

    @TempDir Path dir;

    private static String row(int readingLength, String id) {
        return "あ".repeat(readingLength) + "\t" + id + "\t1\tx.tsv";
    }

    @Test
    void bandCountsCodePointsWithoutBunsetsuMarks() {
        assertEquals(0, SampleByLengthOp.band("あ".repeat(19) + "\tk"));
        assertEquals(1, SampleByLengthOp.band("あ".repeat(10) + "|" + "あ".repeat(10) + "\tk"));
        assertEquals(4, SampleByLengthOp.band("あ".repeat(59) + "\tk"));
        assertEquals(5, SampleByLengthOp.band("あ".repeat(60) + "\tk"));
        // a character outside the BMP is one code point (two UTF-16 units)
        assertEquals(0, SampleByLengthOp.band("𠀋".repeat(19) + "\tk"));
    }

    @Test
    void choosesTheReferenceSharesAndKeepsTheOrder() throws Exception {
        List<String> ref = new ArrayList<>(List.of("hiragana\tkanji\tpage\tsource"));
        for (int i = 0; i < 10; i++) ref.add(row(10, "r"));   // <20: 10
        for (int i = 0; i < 30; i++) ref.add(row(65, "r"));   // 60+: 30
        Path reference = dir.resolve("ref.tsv");
        Files.write(reference, ref, StandardCharsets.UTF_8);

        Path in = Files.createDirectory(dir.resolve("in"));
        List<String> a = new ArrayList<>(List.of("hiragana\tkanji\tpage\tsource"));
        for (int i = 0; i < 100; i++) a.add(row(10, "s" + i));   // plenty of short rows
        List<String> b = new ArrayList<>(List.of("hiragana\tkanji\tpage\tsource"));
        for (int i = 0; i < 12; i++) b.add(row(70, "l" + i));    // 12 long rows limit the total to 16
        b.add(row(25, "m"));                                     // a band the reference does not have
        Files.write(in.resolve("fw_1_pairs.tsv"), a, StandardCharsets.UTF_8);
        Files.write(in.resolve("fw_2_pairs.tsv"), b, StandardCharsets.UTF_8);

        Path out = dir.resolve("out.tsv");
        ByteArrayOutputStream report = new ByteArrayOutputStream();
        int status = new SampleByLengthOp().run(new String[] {reference.toString(), in.toString(), out.toString()},
                new PrintStream(report, true, StandardCharsets.UTF_8));
        assertEquals(0, status);

        List<String> lines = Files.readAllLines(out, StandardCharsets.UTF_8);
        assertEquals("hiragana\tkanji\tpage\tsource", lines.get(0));
        List<String> ids = lines.subList(1, lines.size()).stream().map(l -> l.split("\t")[1]).toList();
        assertEquals(4, ids.stream().filter(s -> s.startsWith("s")).count());
        assertEquals(12, ids.stream().filter(s -> s.startsWith("l")).count());
        assertFalse(ids.contains("m"));
        // short rows (file 1) come before long rows (file 2), and each file keeps its line order
        List<String> shorts = ids.subList(0, 4);
        List<Integer> numbers = shorts.stream().map(s -> Integer.parseInt(s.substring(1))).toList();
        assertEquals(numbers.stream().sorted().toList(), numbers);
        assertTrue(ids.subList(4, 16).stream().allMatch(s -> s.startsWith("l")));
    }

    @Test
    void writesNothingBelowMinRows() throws Exception {
        Path reference = dir.resolve("ref.tsv");
        Files.write(reference, List.of("h", row(10, "r"), row(65, "r")), StandardCharsets.UTF_8);
        Path in = Files.createDirectory(dir.resolve("in"));
        Files.write(in.resolve("a_pairs.tsv"), List.of("h", row(10, "s"), row(65, "l")), StandardCharsets.UTF_8);
        Path out = dir.resolve("out.tsv");
        int status = new SampleByLengthOp().run(
                new String[] {reference.toString(), in.toString(), out.toString(), "--min-rows", "3"},
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertEquals(1, status);
        assertFalse(Files.exists(out));
    }

    @Test
    void aReferenceWithoutRowsIsRefusedWithAMessage() throws Exception {
        Path reference = dir.resolve("empty-ref.tsv");
        Files.writeString(reference, "hiragana\tkanji\tpage\tsource\n", StandardCharsets.UTF_8);
        Path in = Files.createDirectory(dir.resolve("in-empty-ref"));
        Files.write(in.resolve("fw_1_pairs.tsv"), List.of("hiragana\tkanji\tpage\tsource", row(10, "s")),
                StandardCharsets.UTF_8);
        assertThrows(IllegalArgumentException.class, () -> new SampleByLengthOp().run(
                new String[] {reference.toString(), in.toString(), dir.resolve("o.tsv").toString()},
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));
    }

    @Test
    void anEmptyPairsFileIsSkipped() throws Exception {
        Path reference = dir.resolve("ref2.tsv");
        Files.write(reference, List.of("hiragana\tkanji\tpage\tsource", row(10, "r")), StandardCharsets.UTF_8);
        Path in = Files.createDirectory(dir.resolve("in-with-empty"));
        Files.write(in.resolve("fw_1_pairs.tsv"), new byte[0]);
        Files.write(in.resolve("fw_2_pairs.tsv"), List.of("hiragana\tkanji\tpage\tsource", row(10, "s")),
                StandardCharsets.UTF_8);
        Path out = dir.resolve("o2.tsv");
        int status = new SampleByLengthOp().run(new String[] {reference.toString(), in.toString(), out.toString()},
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertEquals(0, status);
        assertEquals(2, Files.readAllLines(out, StandardCharsets.UTF_8).size());
    }

    @Test
    void whenEveryPairsFileIsEmptyNothingIsWrittenAndTheStatusIsNotZero() throws Exception {
        Path reference = dir.resolve("ref3.tsv");
        Files.write(reference, List.of("hiragana\tkanji\tpage\tsource", row(10, "r")), StandardCharsets.UTF_8);
        Path in = Files.createDirectory(dir.resolve("in-all-empty"));
        Files.write(in.resolve("fw_1_pairs.tsv"), new byte[0]);
        Files.write(in.resolve("fw_2_pairs.tsv"), new byte[0]);
        Path out = dir.resolve("o3.tsv");
        int status = new SampleByLengthOp().run(new String[] {reference.toString(), in.toString(), out.toString()},
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertEquals(1, status);
        assertFalse(Files.exists(out));
    }
}
