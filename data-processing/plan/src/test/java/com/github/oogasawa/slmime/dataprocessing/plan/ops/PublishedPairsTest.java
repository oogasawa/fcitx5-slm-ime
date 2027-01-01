package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Checks {@link PublishedPairs} on small files made for the cases of the rule. */
class PublishedPairsTest {

    @TempDir
    Path dir;

    /** Line {@code n} of the paragraphs is {@code title-n TAB} the given text, or a filler text. */
    private Path jawiki(String... lines) throws IOException {
        List<String> all = new ArrayList<>();
        for (int n = 1; n <= 401; n++) {
            all.add("title-" + n + "\tfiller paragraph " + n);
        }
        for (int i = 0; i < lines.length; i += 2) {
            int n = Integer.parseInt(lines[i]);
            all.set(n - 1, "title-" + n + "\t" + lines[i + 1]);
        }
        return write("jawiki_text.tsv", all);
    }

    private Path write(String name, List<String> lines) throws IOException {
        Path file = dir.resolve(name);
        Files.write(file, lines, StandardCharsets.UTF_8);
        return file;
    }

    private Path testA(String... texts) throws IOException {
        List<String> lines = new ArrayList<>(List.of("reading\ttext\ttitle"));
        for (String text : texts) {
            lines.add("よみ\t" + text + "\tt");
        }
        return write("test-A.tsv", lines);
    }

    private static String row(String reading, String kanji, int page, int chunk) {
        return reading + "\t" + kanji + "\t" + page + "\t" + String.format("wiki_%07d.tsv", chunk);
    }

    @Test
    void titlesComeFromTheParagraphOfTheChunkAndPage() throws IOException {
        Path paragraphs = jawiki("3", "今日は いい天気です。明日は雨です。",
                "205", "ＡＢＣの会社は東京にある。",
                "210", "全く別の話題の段落である。");
        Path bunsetsu = write("bunsetsu.tsv", List.of("hiragana\tkanji\tpage\tsource",
                row("きょうは|いい", "今日は|いい", 3, 0),
                row("あしたは", "明日は", 3, 0) + "\tskip",
                row("きょうは|いい", "今日は|いい", 3, 0),
                row("えーびーしーの|かいしゃ", "ABCの|会社", 5, 1),
                row("とうきょうに|ある|びる", "東京に|ある|ビルの|話", 5, 1),
                row("ぜんぜん", "まるで関係の無い言葉の列だ", 10, 1)));
        Path out = dir.resolve("out.tsv");

        PublishedPairs.Written written = PublishedPairs.write(bunsetsu, paragraphs, testA("無関係"), out, 0, 1);

        assertEquals(List.of("reading\ttext\ttitle",
                "きょうは|いい\t今日は|いい\ttitle-3",
                "きょうは|いい\t今日は|いい\ttitle-3",
                "えーびーしーの|かいしゃ\tABCの|会社\ttitle-205",
                "とうきょうに|ある|びる\t東京に|ある|ビルの|話\ttitle-205",
                "ぜんぜん\tまるで関係の無い言葉の列だ\t"), Files.readAllLines(out, StandardCharsets.UTF_8));
        assertEquals(new PublishedPairs.Written(5, 1, 1), written);
    }

    @Test
    void aRowPastTheEndOfTheParagraphsHasNoTitle() throws IOException {
        Path paragraphs = jawiki();
        Path bunsetsu = write("bunsetsu.tsv", List.of("hiragana\tkanji\tpage\tsource",
                row("ふぃらー", "filler", 1, 0), row("ふぃらー", "filler", 1, 9)));
        Path out = dir.resolve("out.tsv");

        PublishedPairs.write(bunsetsu, paragraphs, testA("無関係"), out, 0, 1);

        assertEquals(List.of("reading\ttext\ttitle", "ふぃらー\tfiller\ttitle-1", "ふぃらー\tfiller\t"),
                Files.readAllLines(out, StandardCharsets.UTF_8));
    }

    @Test
    void aSentenceOfTheTestDataStopsItAndWritesNothing() throws IOException {
        Path paragraphs = jawiki("1", "今日はいい天気です。");
        Path bunsetsu = write("bunsetsu.tsv", List.of("hiragana\tkanji\tpage\tsource",
                row("きょうは|いい|てんきです", "今日は|いい|天気です", 1, 0)));
        Path out = dir.resolve("out.tsv");

        assertThrows(IllegalStateException.class,
                () -> PublishedPairs.write(bunsetsu, paragraphs, testA("今日は|いい|天気です"), out, 0, 1));
        assertFalse(Files.exists(out));
        assertFalse(Files.exists(dir.resolve("out.tsv.part")));
    }

    @Test
    void rowsThatGoBackInTheParagraphsStopIt() throws IOException {
        Path paragraphs = jawiki();
        Path bunsetsu = write("bunsetsu.tsv", List.of("hiragana\tkanji\tpage\tsource",
                row("ふぃらー", "filler", 5, 1), row("ふぃらー", "filler", 4, 1)));
        Path out = dir.resolve("out.tsv");

        assertThrows(IllegalStateException.class,
                () -> PublishedPairs.write(bunsetsu, paragraphs, testA("無関係"), out, 0, 1));
        assertFalse(Files.exists(out));
    }

    @Test
    void aShareOfEmptyTitlesOutsideTheBoundsStopsIt() throws IOException {
        Path paragraphs = jawiki();
        Path bunsetsu = write("bunsetsu.tsv", List.of("hiragana\tkanji\tpage\tsource",
                row("ふぃらー", "filler", 1, 0), row("べつ", "全く別の文", 2, 0)));
        Path out = dir.resolve("out.tsv");

        assertThrows(IllegalStateException.class,
                () -> PublishedPairs.write(bunsetsu, paragraphs, testA("無関係"), out, 0, 0.4));
        assertFalse(Files.exists(out));
        assertThrows(IllegalStateException.class,
                () -> PublishedPairs.write(bunsetsu, paragraphs, testA("無関係"), out, 0.6, 1));
        assertFalse(Files.exists(out));
    }

    @Test
    void theSharedPartDecidesForASentenceThatIsNotInTheParagraph() {
        assertEquals(3, PublishedPairs.longestSharedPart("abcxyz", "zzabczz"));
        assertEquals(0, PublishedPairs.longestSharedPart("abc", "xyz"));
        assertTrue(PublishedPairs.fromParagraph("abcdefghij", "__abc__"));
        assertFalse(PublishedPairs.fromParagraph("abcdefghij", "__ab__"));
        assertEquals("ABC会社", PublishedPairs.normalize("ＡＢＣ　会社 \t"));
        assertTrue(PublishedPairs.isSkip(new String[] {"a", "b", "1", "s", "", "skip"}));
        assertFalse(PublishedPairs.isSkip(new String[] {"a", "b", "1", "skip"}));
    }
}
