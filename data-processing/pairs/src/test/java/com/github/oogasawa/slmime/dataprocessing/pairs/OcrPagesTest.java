package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link OcrPages}. */
class OcrPagesTest {

    @TempDir
    Path dir;

    @Test
    void aPageNumberTooLongForAnIntIsSkippedAndTheOtherPagesAreRead() throws IOException {
        Path chunk = dir.resolve("chunk.tsv");
        Files.writeString(chunk, "hiragana\tkanji\tpage\n\t今日は晴れ\t1\n\t明日は雨\t12345678901\n");
        OcrPages pages = new OcrPages();
        assertTrue(pages.loadFile(chunk.toString()).isSuccess());
        assertTrue(pages.nextPage().isSuccess());
        assertEquals("今日は晴れ", pages.getPageText().getResult());
        assertTrue(!pages.nextPage().isSuccess());
    }
}
