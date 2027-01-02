package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the whole operation with a stub segmenter. The expected files come from running the Python clean_file with the
 * same stub (a longest-match table tokenizer; see the TABLE below) on the same input.
 */
class CleanReadingsOpTest {

    private static final Map<String, String> TABLE = Map.ofEntries(Map.entry("今日", "キョウ"),
            Map.entry("会社", "カイシャ"), Map.entry("本日", "ホンジツ"), Map.entry("大晦日", "オオミソカ"),
            Map.entry("学校", "ガッコウ"), Map.entry("山川", "ヤマカワ"), Map.entry("晴天", "セイテン"),
            Map.entry("三ヶ月", "サンカゲツ"), Map.entry("手間", "テマ"), Map.entry("人々", "ヒトビト"),
            Map.entry("認め", "ミトメ"), Map.entry("別部司馬", "ベツブシバ"));

    /** Greedy longest match over code points; offsets are UTF-16 indexes. */
    static Segmenter stub() {
        return sentence -> {
            List<Segmenter.Token> out = new ArrayList<>();
            int i = 0;
            while (i < sentence.length()) {
                boolean found = false;
                for (int n = 6; n >= 1 && !found; n--) {
                    int cps = 0;
                    int end = i;
                    while (cps < n && end < sentence.length()) {
                        end = sentence.offsetByCodePoints(end, 1);
                        cps++;
                    }
                    if (cps < n) {
                        continue;
                    }
                    String w = sentence.substring(i, end);
                    if (TABLE.containsKey(w)) {
                        out.add(new Segmenter.Token(i, end, w, TABLE.get(w)));
                        i = end;
                        found = true;
                    }
                }
                if (!found) {
                    int end = sentence.offsetByCodePoints(i, 1);
                    String c = sentence.substring(i, end);
                    out.add(new Segmenter.Token(i, end, c, Checker.hasKanji(c) ? "" : c));
                    i = end;
                }
            }
            return out;
        };
    }

    @Test
    void outputIsByteEqualToThePython(@TempDir Path tmp) throws Exception {
        Path in = CheckerTest.resource("pairs-in");
        Path out = tmp.resolve("out");
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        CleanReadingsOp.execute(in, out, CheckerTest.resource("kanjidic2-mini.xml.gz"),
                CheckerTest.resource("jmdict-mini.tsv"), 2, 0, CleanReadingsOpTest::stub,
                new PrintStream(stdout, true, StandardCharsets.UTF_8));
        Path expected = CheckerTest.resource("expected");
        for (String name : List.of("wiki_0000001_pairs.tsv", "wiki_0000002_pairs.tsv", "changes.tsv")) {
            assertEquals(-1L, Files.mismatch(expected.resolve(name), out.resolve(name)), name);
        }
        assertEquals(Files.readString(expected.resolve("stdout.txt")), stdout.toString(StandardCharsets.UTF_8));
        try (var files = Files.list(out)) {
            assertEquals(3, files.count());
        }
    }

    @Test
    void limitTakesTheFirstChunksOnly(@TempDir Path tmp) throws Exception {
        Path out = tmp.resolve("out");
        CleanReadingsOp.execute(CheckerTest.resource("pairs-in"), out, CheckerTest.resource("kanjidic2-mini.xml.gz"),
                CheckerTest.resource("jmdict-mini.tsv"), 1, 1, CleanReadingsOpTest::stub,
                new PrintStream(new ByteArrayOutputStream()));
        assertEquals(true, Files.exists(out.resolve("wiki_0000001_pairs.tsv")));
        assertEquals(false, Files.exists(out.resolve("wiki_0000002_pairs.tsv")));
    }

    /**
     * A row whose reading and text have different numbers of bunsetsu is checked as one piece and is never changed; it
     * is neither counted as fixed nor written to the log of the changes.
     */
    @Test
    void aRowThatWasNotChangedIsNotCountedAsFixed(@TempDir Path tmp) throws Exception {
        Path in = Files.createDirectory(tmp.resolve("in"));
        Files.writeString(in.resolve("wiki_0000009_pairs.tsv"),
                "hiragana\tkanji\tpage\tsource\n"
                + "がっこう|の|やまがわ|で\t学校|の|山川\t1\twiki_x\n",
                StandardCharsets.UTF_8);
        Path out = tmp.resolve("out");
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        CleanReadingsOp.execute(in, out, CheckerTest.resource("kanjidic2-mini.xml.gz"),
                CheckerTest.resource("jmdict-mini.tsv"), 1, 0, CleanReadingsOpTest::stub,
                new PrintStream(stdout, true, StandardCharsets.UTF_8));
        String report = stdout.toString(StandardCharsets.UTF_8);
        assertEquals("", Files.readString(out.resolve("changes.tsv")));
        assertEquals("rows=1 bunsetsu=1 ng=1 fixed=0 rows_changed=1 rows_skipped=1\n"
                + "ng 100.00 % of the bunsetsu; fixed 0.0 % of them; rows skipped 100.00 %\n", report);
        assertEquals("hiragana\tkanji\tpage\tsource\n"
                + "がっこう|の|やまがわ|で\t学校|の|山川\t1\twiki_x\tskip\n",
                Files.readString(out.resolve("wiki_0000009_pairs.tsv")));
    }

    /** The reading of every row is written in hiragana, whether the row is corrected or not. */
    @Test
    void everyReadingIsWrittenInHiragana(@TempDir Path tmp) throws Exception {
        Path in = Files.createDirectory(tmp.resolve("in"));
        Files.writeString(in.resolve("wiki_0000009_pairs.tsv"),
                "hiragana\tkanji\tpage\tsource\n"
                + "アンパサンドの|がっこう\tアンパサンドの|学校\t1\twiki_x\n"
                + "アンパサンドの|まちがい\tアンパサンドの|学校ヴァ\t1\twiki_x\n",
                StandardCharsets.UTF_8);
        Path out = tmp.resolve("out");
        CleanReadingsOp.execute(in, out, CheckerTest.resource("kanjidic2-mini.xml.gz"),
                CheckerTest.resource("jmdict-mini.tsv"), 1, 0, CleanReadingsOpTest::stub,
                new PrintStream(new ByteArrayOutputStream()));
        assertEquals("hiragana\tkanji\tpage\tsource\n"
                + "あんぱさんどの|がっこう\tアンパサンドの|学校\t1\twiki_x\n"
                + "あんぱさんどの|がっこうゔぁ\tアンパサンドの|学校ヴァ\t1\twiki_x\n",
                Files.readString(out.resolve("wiki_0000009_pairs.tsv")));
    }
}
