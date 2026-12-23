package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class SourceIdsTest {

    private static CharTokenizer tokenizer() throws Exception {
        Path file = Files.createTempFile("tokenizer", ".json");
        Files.writeString(file, "{\"[PAD]\": 0, \"[BOS]\": 1, \"[EOS]\": 2, \"[UNK]\": 3, \"[SEP]\": 4, "
                + "\"あ\": 5, \"い\": 6, \"漢\": 7, \"字\": 8}");
        return CharTokenizer.load(file.toString());
    }

    private static List<Integer> ids(String context, String reading, int contextChars) throws Exception {
        return SourceIds.withHints(tokenizer(), context, reading, contextChars, List.of(), 128);
    }

    @Test
    void theModelReadsTheContextASeparatorTheReadingAndEos() throws Exception {
        assertEquals(List.of(7, 8, 4, 5, 6, 2), ids("漢字", "あい", 48));
    }

    @Test
    void anEmptyContextStillGivesTheSeparator() throws Exception {
        assertEquals(List.of(4, 5, 2), ids("", "あ", 48));
        assertEquals(List.of(4, 5, 2), ids(null, "あ", 48));
    }

    @Test
    void onlyTheEndOfALongContextIsKept() throws Exception {
        assertEquals(List.of(8, 4, 5, 2), ids("漢字", "あ", 1));
    }

    @Test
    void anUnknownCharacterIsUnk() throws Exception {
        assertEquals(List.of(4, 3, 2), ids("", "ん", 48));
    }
}
