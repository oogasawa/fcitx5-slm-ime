package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link AddWikiTitle}. */
class AddWikiTitleTest {

    private static final String HEADER = "hiragana\tkanji\tpage\tsource\n";

    @TempDir
    Path dir;

    @Test
    void aSentenceWithASmallChangeIsFromTheArticle() {
        assertTrue(AddWikiTitle.isFrom("大学教育を|含めて|暗記教育である。", "特徴は、大学教育も含めて暗記教育である。"));
    }

    @Test
    void anAnswerOfTheLanguageModelIsNotFromTheArticle() {
        assertFalse(AddWikiTitle.isFrom("申し訳|ございません。|対象と|なる|テキストが|入力|されていません。",
                "周南警察署は、山口県警察の警察署である。"));
    }

    @Test
    void aPageWithoutAParagraphStopsTheTool() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> run("ひ\t日\t3\twiki_0000001.tsv\n"));
    }

    @Test
    void eachPairGetsTheTitleOfItsParagraph() throws IOException {
        // The chunks are out of order, as in the training file; one pair is skipped and one is not from the article.
        String out = run("やまの|はなし。\t山の|話。\t2\twiki_0000001.tsv\n"
                + "さいしょの|ぶん。\t最初の|文。\t1\twiki_0000000.tsv\n"
                + "すてる。\t最初の文。\t1\twiki_0000000.tsv\tskip\n"
                + "こわれた|ぎょう。\t壊れた|\t行。\t124\tskip\n"
                + "ごていじ|ください。\tご提示|ください。\t1\twiki_0000001.tsv\n");
        assertEquals("reading\ttext\ttitle\n"
                + "やまの|はなし。\t山の|話。\tT201\n"
                + "さいしょの|ぶん。\t最初の|文。\tT0\n"
                + "ごていじ|ください。\tご提示|ください。\t\n", out);
    }

    @Test
    void theNumberOfParagraphsInAChunkCanBeGiven() throws IOException {
        Path a = Files.writeString(dir.resolve("articles.tsv"), "T0\t最初の文。\nT1\t次の文。\nT2\t山の話。\n");
        Path in = Files.writeString(dir.resolve("pairs.tsv"), HEADER + "やまの|はなし。\t山の|話。\t1\twiki_0000001.tsv\n");
        Path out = dir.resolve("out.tsv");
        AddWikiTitle.main(new String[] {"--pages-per-chunk", "2", a.toString(), in.toString(), out.toString()});
        assertEquals("reading\ttext\ttitle\nやまの|はなし。\t山の|話。\tT2\n", Files.readString(out));
    }

    /** Runs the tool on 202 paragraphs, titled T0 to T201, and gives the output. */
    private String run(String pairs) throws IOException {
        StringBuilder articles = new StringBuilder("T0\t最初の 文。\n\nblank\t \n");
        for (int i = 1; i < 201; i++) {
            articles.append("T").append(i).append("\t段落である。\n");
        }
        articles.append("T201\t昔の山の話。\n");
        Path a = Files.writeString(dir.resolve("articles.tsv"), articles);
        Path in = Files.writeString(dir.resolve("pairs.tsv"), HEADER + pairs);
        Path out = dir.resolve("out.tsv");
        AddWikiTitle.main(new String[] {a.toString(), in.toString(), out.toString()});
        return Files.readString(out);
    }
}
