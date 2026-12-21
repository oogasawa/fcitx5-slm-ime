package com.github.oogasawa.slmime.dataprocessing.prod.engineeval;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EngineEvaluationTest {

    private static final Path DUMP = Path.of("/bin/conversion-dump");
    private static final Path WEIGHTS = Path.of("/m/model.bin");
    private static final Path TOKENIZER = Path.of("/m/tokenizer.json");

    @Test
    void theTableOfHintsIsAnArgumentOnlyWhenThereIsOne() {
        assertEquals(List.of("nice", "-n", "19", "/bin/conversion-dump", "/m/model.bin", "/m/tokenizer.json"),
                EngineEvaluation.dumpCommand(DUMP, WEIGHTS, TOKENIZER, null));
        assertEquals(List.of("nice", "-n", "19", "/bin/conversion-dump", "/m/model.bin", "/m/tokenizer.json",
                "/d/hard_words.tsv"),
                EngineEvaluation.dumpCommand(DUMP, WEIGHTS, TOKENIZER, Path.of("/d/hard_words.tsv")));
    }
}
