package com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.oogasawa.slmime.dataprocessing.prod.BuildContextDataOp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The expected files were written by prep/build_dataset_g.py (Python 3.12) on the same input. */
class ContextDataBuilderTest {

    private static final Path RES = Paths.get("src/test/resources/build-context-data");

    @TempDir Path tmp;

    private void check(String expected, String... extra) throws Exception {
        Path out = tmp.resolve("out");
        String[] args = new String[2 + extra.length];
        args[0] = RES.resolve("pairs").toString();
        args[1] = out.toString();
        System.arraycopy(extra, 0, args, 2, extra.length);
        PrintStream saved = System.out;
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        // the operation writes its statistics to the real stdout descriptor, so run the builder directly
        ContextDataBuilder.Options o = new ContextDataBuilder.Options();
        parse(o, extra);
        ContextDataBuilder.build(RES.resolve("pairs"), out, o, new PrintStream(stdout, true, StandardCharsets.UTF_8));
        for (String f : List.of("train.tsv", "valid.tsv", "test.tsv")) {
            assertArrayEquals(Files.readAllBytes(RES.resolve(expected).resolve(f)),
                    Files.readAllBytes(out.resolve(f)), f);
        }
        assertArrayEquals(Files.readAllBytes(RES.resolve(expected + ".stdout")), stdout.toByteArray(), "stdout");
    }

    private static void parse(ContextDataBuilder.Options o, String[] a) {
        for (int i = 0; i < a.length; i++) {
            switch (a[i]) {
                case "--context-chars" -> o.contextChars = Integer.parseInt(a[++i]);
                case "--valid-percent" -> o.validPercent = Integer.parseInt(a[++i]);
                case "--test-percent" -> o.testPercent = Integer.parseInt(a[++i]);
                case "--empty-percent" -> o.emptyPercent = Integer.parseInt(a[++i]);
                case "--partial-end-percent" -> o.partialEndPercent = Integer.parseInt(a[++i]);
                case "--partial-start-percent" -> o.partialStartPercent = Integer.parseInt(a[++i]);
                case "--hiragana-source" -> o.hiraganaSource = true;
                case "--page-is-document" -> {
                    o.pageIsDocument = new java.util.ArrayList<>();
                    while (i + 1 < a.length && !a[i + 1].startsWith("--")) {
                        o.pageIsDocument.add(a[++i]);
                    }
                }
                default -> throw new IllegalArgumentException(a[i]);
            }
        }
    }

    @Test void plainRows() throws Exception {
        check("expected_plain");
    }

    @Test void contextWithBothTwins() throws Exception {
        check("expected_ctx", "--context-chars", "12", "--valid-percent", "10", "--test-percent", "10",
                "--empty-percent", "20", "--partial-end-percent", "60", "--partial-start-percent", "60",
                "--hiragana-source");
    }

    @Test void contextWithPageIsDocumentPrefixes() throws Exception {
        check("expected_ctx2", "--context-chars", "5", "--empty-percent", "0", "--partial-end-percent", "100",
                "--page-is-document", "wiki_", "fw_");
    }

    @Test void operationParsesArguments() throws Exception {
        Path out = tmp.resolve("op");
        int status = new BuildContextDataOp().run(new String[] {
            RES.resolve("pairs").toString(), out.toString(), "--context-chars=12", "--valid-percent", "10",
            "--test-percent", "10", "--partial-end-percent", "60", "--partial-start-percent", "60",
            "--hiragana-source"});
        assertEquals(0, status);
        assertArrayEquals(Files.readAllBytes(RES.resolve("expected_ctx/train.tsv")),
                Files.readAllBytes(out.resolve("train.tsv")));
    }

    @Test void splitOfMatchesPython() {
        // python3: zlib.crc32(b"wiki_000_pairs.tsv") % 100 etc. are covered by the expected files; spot check.
        assertEquals("train", ContextDataBuilder.splitOf("x", 0, 0));
        assertEquals("valid", ContextDataBuilder.splitOf("x", 100, 0));
        assertEquals("test", ContextDataBuilder.splitOf("x", 0, 100));
    }

    @Test void pythonWhitespaceAndCodePointOrder() {
        assertEquals("a", ContextDataBuilder.pyStrip(" \u001f a　\u0085"));
        // U+FF5E (BMP) sorts before U+1F600 by code point but after it by UTF-16 unit.
        assertEquals(true, ContextDataBuilder.compareCodePoints("～", "😀") < 0);
        assertEquals("😀b", ContextDataBuilder.lastCodePoints("a😀b", 2));
    }

    @Test void readLinesUniversalNewlines() throws IOException {
        Path p = tmp.resolve("n.txt");
        Files.write(p, "a\r\nb\rc\nd".getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("a", "b", "c", "d"), ContextDataBuilder.readLines(p));
    }

    @Test void readLinesCrLfAcrossBufferEdge() throws IOException {
        Path p = tmp.resolve("edge.txt");
        String first = "x".repeat((1 << 16) - 1);
        Files.write(p, (first + "\r\nb\n\n").getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of(first, "b", ""), ContextDataBuilder.readLines(p));
    }

    @Test void buildSplitKeepsUnnamedRowInItsChunk() throws IOException {
        Path in = tmp.resolve("rows.tsv");
        Files.write(in, ("hiragana\tkanji\tpage\tsource\n"
                + "あ\t亜\t1\twiki_0000001.tsv\n"
                + "い\t伊\t1\tshifted\n"
                + "う\t宇\t1\twiki_0000001.tsv\n"
                + "え\t江\t1\twiki_0000002.tsv\n").getBytes(StandardCharsets.UTF_8));
        ContextDataBuilder.Options o = new ContextDataBuilder.Options();
        java.io.ByteArrayOutputStream log = new java.io.ByteArrayOutputStream();
        ContextDataBuilder.buildSplit(in, "valid", tmp.resolve("out.tsv"), o, new java.io.PrintStream(log, true,
                StandardCharsets.UTF_8));
        assertEquals(true, log.toString(StandardCharsets.UTF_8).contains("valid: 2 chunks, 4 rows"));
    }

    @Test void buildSplitGivesBoundaryRowToChunkBefore() throws IOException {
        Path in = tmp.resolve("boundary.tsv");
        Files.write(in, ("あ\t亜\t1\twiki_0000001.tsv\n"
                + "い\t伊\t1\tshifted\n"
                + "え\t江\t1\twiki_0000002.tsv\n").getBytes(StandardCharsets.UTF_8));
        java.io.ByteArrayOutputStream log = new java.io.ByteArrayOutputStream();
        ContextDataBuilder.buildSplit(in, "valid", tmp.resolve("boundary-out.tsv"), new ContextDataBuilder.Options(),
                new java.io.PrintStream(log, true, StandardCharsets.UTF_8));
        String text = log.toString(StandardCharsets.UTF_8);
        assertEquals(true, text.contains("valid: 2 chunks, 3 rows"));
        assertEquals(true, text.contains("given to the chunk before them: 1"));
    }

    @Test void buildSplitRejectsFirstRowWithoutChunk() throws IOException {
        Path in = tmp.resolve("bad.tsv");
        Files.write(in, ("い\t伊\t1\tshifted\n"
                + "え\t江\t1\twiki_0000002.tsv\n").getBytes(StandardCharsets.UTF_8));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> ContextDataBuilder
                .buildSplit(in, "valid", tmp.resolve("bad-out.tsv"), new ContextDataBuilder.Options(),
                        new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, StandardCharsets.UTF_8)));
    }
}
