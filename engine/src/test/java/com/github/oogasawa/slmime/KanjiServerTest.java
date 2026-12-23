package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

class KanjiServerTest {

    /** A message of several lines, as a parser gives them, stays valid JSON. */
    @Test
    void theAnswerToAFailedRequestIsValidJson() {
        String message = "bad \"input\"\n\tat line 1 \\ 2";
        String answer = KanjiServer.errorJson(message);
        // JSON has no control character inside a string (gson reads one all the same)
        assertTrue(answer.chars().noneMatch(c -> c < 0x20), answer);
        assertEquals(message, JsonParser.parseString(answer).getAsJsonObject()
                .get("error").getAsString());
    }
}
