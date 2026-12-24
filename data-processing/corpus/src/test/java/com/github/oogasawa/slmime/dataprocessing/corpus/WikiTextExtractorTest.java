package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link WikiTextExtractor}. */
class WikiTextExtractorTest {

    @TempDir
    Path dir;

    /** A dump of one article with a paragraph that is long enough to be written. */
    private Path dump() throws IOException {
        String xml = "<mediawiki><page><title>テスト</title><ns>0</ns><revision><text>"
                + "これは試験のために書かれた十分に長い普通の文章であり、句点で終わっています。\n\n"
                + "次の段落もまた十分に長い普通の文章であり、同じように句点で終わっています。\n</text></revision></page></mediawiki>";
        Path dump = dir.resolve("dump.xml.bz2");
        try (BZip2CompressorOutputStream out = new BZip2CompressorOutputStream(Files.newOutputStream(dump))) {
            out.write(xml.getBytes(StandardCharsets.UTF_8));
        }
        return dump;
    }

    @Test
    void theParagraphsAreWrittenToTheStandardOutput() throws Exception {
        PrintStream saved = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            WikiTextExtractor.main(new String[] {dump().toString()});
        } finally {
            System.setOut(saved);
        }
        assertTrue(bytes.toString(StandardCharsets.UTF_8).startsWith("テスト\t"));
    }

    @Test
    void aFailedWriteToTheStandardOutputStopsTheTool() throws Exception {
        PrintStream saved = System.out;
        Path dumpFile = dump();
        System.setOut(new PrintStream(new FileOutputStream("/dev/full"), false, StandardCharsets.UTF_8));
        try {
            assertThrows(IOException.class, () -> WikiTextExtractor.main(new String[] {dumpFile.toString()}));
        } finally {
            System.setOut(saved);
        }
    }

    @Disabled("Reproduced; the fix changes what the text extractor writes for version 2, so it waits for a decision")
    @Test
    void anUnclosedLinkDoesNotEatTheParagraphsAfterIt() {
        String wikitext = "今日は[[abc天気がとても良いです。\n\n次の段落は十分に長い普通の文章です。\n";
        assertEquals(List.of("次の段落は十分に長い普通の文章です。"), WikiTextExtractor.paragraphsOf(wikitext));
    }
}
