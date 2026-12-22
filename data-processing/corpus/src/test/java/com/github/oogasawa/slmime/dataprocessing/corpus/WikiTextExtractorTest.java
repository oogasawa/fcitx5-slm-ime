package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/** Tests of {@link WikiTextExtractor}. */
class WikiTextExtractorTest {

    @Disabled("Reproduced; the fix changes what the text extractor writes for version 2, so it waits for a decision")
    @Test
    void anUnclosedLinkDoesNotEatTheParagraphsAfterIt() {
        String wikitext = "今日は[[abc天気がとても良いです。\n\n次の段落は十分に長い普通の文章です。\n";
        assertEquals(List.of("次の段落は十分に長い普通の文章です。"), WikiTextExtractor.paragraphsOf(wikitext));
    }
}
