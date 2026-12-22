package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** The limits {@link HintRows} refuses instead of failing later or doing something else than asked. */
class HintRowsLimitsTest {

    private static final Map<String, List<String>> WORDS = Map.of("いでんけん", List.of("遺伝研"));

    @Test
    void noWorkersIsRefusedWithAClearError(@TempDir Path dir) throws IOException {
        Path in = dir.resolve("in.tsv");
        Files.writeString(in, "あ\tあ\n", StandardCharsets.UTF_8);
        HintRows rows = new HintRows(WORDS, 6, 4, 192, 0);
        assertThrows(IllegalArgumentException.class, () -> rows.convertFile(in, dir.resolve("out.tsv"), false, 0));
    }

    @Test
    void zeroHintsInARowIsRefusedInsteadOfMeaningNoLimit() {
        assertThrows(IllegalArgumentException.class, () -> new HintRows(WORDS, 6, 0, 192, 0));
        assertThrows(IllegalArgumentException.class, () -> HintRows.answerAware(WORDS, 6, -1, 192, 30));
    }
}
