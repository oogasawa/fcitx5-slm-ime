package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The model as the server uses it, with a small model whose weights are random numbers. The expected scores are those
 * that Transformer::logProbabilities of the C++ engine of version 2 (main 635e87a) gives for the same weights, source
 * and texts.
 *
 * <p>The resource tiny-model/model.pt holds those weights (12 tokens, width 8, 2 heads, 2 and 2 layers, feed forward
 * 16, 32 positions, 4 characters of context). data-processing/src/main/python/export_torchscript.py on main wrote it
 * from a checkpoint made of them.</p>
 */
class KanjiModelTest {

    /** Left in target/ so that the same files can be given to the server. */
    private static final Path DIRECTORY = Path.of("target", "tiny-model");
    private static final Path WEIGHTS = DIRECTORY.resolve("model.pt");
    private static final Path TOKENIZER = DIRECTORY.resolve("tokenizer.json");
    private static final Path NO_DICTIONARY = DIRECTORY.resolve("no-dictionary.tsv");

    @BeforeAll
    static void writeModel() throws IOException {
        Files.createDirectories(DIRECTORY);
        Files.writeString(TOKENIZER, "{\"[PAD]\": 0, \"[BOS]\": 1, \"[EOS]\": 2, \"[UNK]\": 3, \"[SEP]\": 4, "
                + "\"|\": 5, \"か\": 6, \"ん\": 7, \"じ\": 8, \"漢\": 9, \"字\": 10, \"感\": 11}");
        try (InputStream in = KanjiModelTest.class.getResourceAsStream("/tiny-model/model.pt")) {
            Files.copy(in, WEIGHTS, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test
    void theScoresAreThoseOfTheCppEngine() throws Exception {
        try (KanjiModel model = new KanjiModel(WEIGHTS, TOKENIZER, NO_DICTIONARY)) {
            double[] scores = model.scores("かんじ", "漢字", List.of("漢字", "感じ", ""));
            assertArrayEquals(new double[] {-2.672414279, -27.561899138, -3.299735983}, scores, 1e-4);
        }
    }

    @Test
    void onlyTheFirstTextsAreScoredAndALongReadingIsNot() throws Exception {
        try (KanjiModel model = new KanjiModel(WEIGHTS, TOKENIZER, NO_DICTIONARY)) {
            double[] scores = model.scores("かんじ", "", Collections.nCopies(KanjiModel.MOST_SCORED + 1, "漢字"));
            assertEquals(scores[0], scores[KanjiModel.MOST_SCORED - 1], 1e-5);
            assertEquals(Double.NEGATIVE_INFINITY, scores[KanjiModel.MOST_SCORED]);
            assertNull(model.scores("か".repeat(LongReading.LONGEST_PIECE + 1), "", List.of("漢")));
        }
    }
}
