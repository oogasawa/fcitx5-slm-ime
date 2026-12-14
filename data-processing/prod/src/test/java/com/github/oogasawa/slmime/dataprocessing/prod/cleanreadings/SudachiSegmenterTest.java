package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Needs the Sudachi dictionary, so it runs only with {@code -Dsudachi.dict=/path/to/system.dic} (the system.dic of
 * sudachidict_full 20261015) and is skipped otherwise. The expected tokens were written by SudachiPy 0.7.0
 * (split mode C) as begin,end,surface,reading with UTF-16 offsets.
 */
class SudachiSegmenterTest {

    @Test
    void tokensEqualSudachiPy() throws Exception {
        String dict = System.getProperty("sudachi.dict");
        Assumptions.assumeTrue(dict != null && !dict.isEmpty(), "sudachi.dict is not set");
        List<String> sentences = Files.readAllLines(CheckerTest.resource("sudachi-sentences.txt"));
        List<String> expected = Files.readAllLines(CheckerTest.resource("sudachi-tokens-python.txt"));
        assertEquals(expected.size(), sentences.size());
        try (SudachiSegmenter.Loaded loaded = new SudachiSegmenter.Loaded(Path.of(dict))) {
            Segmenter segmenter = loaded.newSegmenter();
            for (int i = 0; i < sentences.size(); i++) {
                StringBuilder sb = new StringBuilder();
                for (Segmenter.Token t : segmenter.tokenize(sentences.get(i))) {
                    sb.append(t.begin()).append(',').append(t.end()).append(',').append(t.surface()).append(',')
                            .append(t.readingForm()).append(' ');
                }
                assertEquals(expected.get(i), sb.toString().trim(), sentences.get(i));
            }
        }
    }
}
