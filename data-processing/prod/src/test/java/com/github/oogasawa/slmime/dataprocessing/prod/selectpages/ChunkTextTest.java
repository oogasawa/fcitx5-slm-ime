package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The sentence splitting and the verdicts of make_chunks.py on tricky text; the expected values come from Python. */
class ChunkTextTest {

    @Test
    void sentencesAndVerdictsAreThoseOfPython() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        int n = 0;
        int singles = 0;
        for (String line : Files.readAllLines(TestFiles.resource("py_chunk_text.jsonl"))) {
            JsonNode c = mapper.readTree(line);
            String text = c.get("text").asText();
            List<String> expected = new ArrayList<>();
            c.get("sentences").forEach(s -> expected.add(s.asText()));
            List<String> sentences = ChunkText.sentencesOf(text);
            assertEquals(expected, sentences, "sentences of case " + n);
            for (int i = 0; i < sentences.size(); i++) {
                JsonNode r = c.get("reasons").get(i);
                assertEquals(r.isNull() ? null : r.asText(), ChunkText.goodSentence(sentences.get(i)),
                        "verdict of " + sentences.get(i) + " in case " + n);
            }
            if (c.has("single")) {
                JsonNode r = c.get("single");
                assertEquals(r.isNull() ? null : r.asText(), ChunkText.goodSentence(text), "single " + n);
                singles++;
            }
            n++;
        }
        assertTrue(n > 60 && singles > 50);
    }
}
