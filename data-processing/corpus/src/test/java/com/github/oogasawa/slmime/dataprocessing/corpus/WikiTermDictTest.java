package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/** Tests of {@link WikiTermDict}. */
class WikiTermDictTest {

    @Disabled("Reproduced; the fix changes the dictionary of version 2, so it waits for a decision")
    @Test
    void aParenthesisAfterTheLeadIsNotTheReadingOfTheTitle() {
        String text = "'''受精'''とは、卵と精子が合わさることである。\n\n== 歴史 ==\n発見者（はっけんしゃ）は不明である。\n";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean emitted = WikiTermDict.emit("受精", text, new PrintStream(bytes, true, StandardCharsets.UTF_8));
        assertFalse(emitted, bytes.toString(StandardCharsets.UTF_8));
    }
}
