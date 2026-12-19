package com.github.oogasawa.slmime.dataprocessing.testa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs test-A's pipeline on a small dump with one paragraph per chunk, so there are chunks wiki_0000000 ... 319.
 * Of these, wiki_0000000 is the only evaluation chunk: wiki_0000313 has the purpose evaluation too, but its name does
 * not end in 0 or 5.
 */
class TestATest {

    static final String HEADING = "hiragana\tkanji\tpage\tsource\n";

    @TempDir
    Path tmp;

    /** 32 articles of 10 paragraphs, with a redirect and a non-article page that must be skipped. */
    static Path dump(Path dir) throws IOException {
        StringBuilder xml = new StringBuilder("<mediawiki>\n");
        xml.append("<page><title>転送</title><ns>0</ns><revision><text>#REDIRECT [[記事0]]</text></revision></page>\n");
        xml.append("<page><title>Help:案内</title><ns>12</ns><revision><text>案内の文章です。案内の文章です。</text></revision></page>\n");
        for (int a = 0; a < 32; a++) {
            xml.append("<page><title>記事").append(a).append("</title><ns>0</ns><revision><text>");
            for (int p = 0; p < 10; p++) {
                xml.append("== 見出し ==\n");
                xml.append("記事").append(a).append("の段落").append(p).append("です。[[東京|東京都]]の話です\n\n");
            }
            xml.append("</text></revision></page>\n");
        }
        xml.append("</mediawiki>\n");
        Path dump = dir.resolve("dump.xml.bz2");
        try (OutputStream o = new BZip2CompressorOutputStream(Files.newOutputStream(dump))) {
            o.write(xml.toString().getBytes(StandardCharsets.UTF_8));
        }
        return dump;
    }

    /** A language model that writes a reading of "よみ" for every row, and records the chunks it was given. */
    static TestA.BunsetsuMaker fakeLlm(List<String> given) {
        return (chunks, outDir, prefix) -> {
            Files.createDirectories(outDir);
            for (Path chunk : chunks) {
                given.add(chunk.getFileName().toString());
                List<String> rows = Files.readAllLines(chunk);
                StringBuilder out = new StringBuilder(HEADING);
                for (String row : rows.subList(1, rows.size())) {
                    String[] f = row.split("\t", -1);
                    out.append("よみ\t").append(f[1]).append('\t').append(f[2]).append('\t').append(chunk.getFileName())
                            .append('\n');
                }
                String name = prefix + chunk.getFileName().toString().replace(".tsv", "_pairs.tsv");
                Files.writeString(outDir.resolve(name), out);
            }
        };
    }

    /** A dictionary that changes "よみ" to "読み", and records the files it was given. */
    static TestA.DictionaryFix fakeDictionary(List<String> given) {
        return (bunsetsuDir, outDir, prefix) -> {
            Files.createDirectories(outDir);
            try (Stream<Path> files = Files.list(bunsetsuDir)) {
                for (Path f : files.filter(f -> f.getFileName().toString().startsWith(prefix)).sorted().toList()) {
                    given.add(f.getFileName().toString());
                    Files.writeString(outDir.resolve(f.getFileName()), Files.readString(f).replace("よみ", "読み"));
                }
            }
        };
    }

    @Test
    void onlyTheEvaluationChunkGoesThroughTheModelAndIntoTestA() throws Exception {
        List<String> toLlm = new ArrayList<>();
        List<String> toDictionary = new ArrayList<>();
        WikipediaDataLayout work = new WikipediaDataLayout(tmp.resolve("work"));

        Path testA = TestA.fromDump(dump(tmp), work, 1, fakeLlm(toLlm), fakeDictionary(toDictionary));

        Path pairIntermediate = work.dir(DataLayout.Form.PAIR_INTERMEDIATE);
        try (Stream<Path> chunks = Files.list(pairIntermediate)) {
            assertEquals(320, chunks.count());
        }
        assertEquals("hiragana\tkanji\tpage\n\t記事0の段落0です。\t1\n\t東京都の話です\t1\n",
                Files.readString(pairIntermediate.resolve("wiki_0000000.tsv")));
        assertEquals(List.of("wiki_0000000.tsv"), toLlm);
        assertEquals(List.of("strategy1-wiki_0000000_pairs.tsv"), toDictionary);
        assertEquals(tmp.resolve("work/wikipedia/4-dict-fixed-bunsetsu/strategy1-eval.tsv"), testA);
        assertEquals(HEADING
                + "読み\t記事0の段落0です。\t1\twiki_0000000.tsv\n"
                + "読み\t東京都の話です\t1\twiki_0000000.tsv\n", Files.readString(testA));
    }

    @Test
    void theNameAloneDecidesTheEvaluationChunks() {
        assertTrue(TestA.isEvaluation(Path.of("wiki_0000000.tsv")));
        assertTrue(TestA.isEvaluation(Path.of("dir/wiki_0000000_pairs.tsv")));
        assertTrue(TestA.isEvaluation(Path.of("dir/strategy1-wiki_0000000_pairs.tsv")));
        assertFalse(TestA.isEvaluation(Path.of("dir/strategy1-wiki_0000313_pairs.tsv")));
        assertEquals(Purpose.EVAL, TestA.purposeOf(Path.of("wiki_0000313.tsv")));
        assertFalse(TestA.isEvaluation(Path.of("wiki_0000313_pairs.tsv")));
        assertEquals(Purpose.VALID, TestA.purposeOf(Path.of("wiki_0000087.tsv")));
        assertEquals(Purpose.TRAIN, TestA.purposeOf(Path.of("wiki_0000005.tsv")));
    }

    @Test
    void fromDictFixedBunsetsuTakesTheEvaluationChunksInNameOrder() throws Exception {
        // wiki_0000465 and wiki_0000825 are the second and third chunks of the real test-A.
        Path fixed = Files.createDirectories(tmp.resolve("fixed"));
        for (String n : List.of("wiki_0000825", "wiki_0000000", "wiki_0000313", "wiki_0000005", "wiki_0000465")) {
            Files.writeString(fixed.resolve(n + "_pairs.tsv"), HEADING + "よ\t" + n + "\t1\tx\n");
        }
        Files.writeString(fixed.resolve("changes.tsv"), "not a chunk\n");

        Path testA = TestA.fromDictFixedBunsetsu(fixed, new WikipediaDataLayout(tmp.resolve("work")));

        assertEquals(HEADING + "よ\twiki_0000000\t1\tx\n" + "よ\twiki_0000465\t1\tx\n" + "よ\twiki_0000825\t1\tx\n",
                Files.readString(testA));
    }

    @Test
    void fromBunsetsuFixesOnlyTheEvaluationChunks() throws Exception {
        Path bunsetsu = Files.createDirectories(tmp.resolve("bunsetsu"));
        for (String n : List.of("wiki_0000000", "wiki_0000313", "wiki_0000005")) {
            Files.writeString(bunsetsu.resolve(n + "_pairs.tsv"), HEADING + "よみ\t" + n + "\t1\tx\n");
        }
        List<String> toDictionary = new ArrayList<>();

        Path testA = TestA.fromBunsetsu(bunsetsu, new WikipediaDataLayout(tmp.resolve("work")), fakeDictionary(toDictionary));

        assertEquals(List.of("strategy1-wiki_0000000_pairs.tsv"), toDictionary);
        assertEquals(HEADING + "読み\twiki_0000000\t1\tx\n", Files.readString(testA));
    }
}
