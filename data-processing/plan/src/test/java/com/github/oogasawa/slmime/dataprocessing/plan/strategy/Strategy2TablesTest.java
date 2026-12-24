package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks where strategy 2 takes the metrics tables of strategy 1, Mozc and Anthy from. */
class Strategy2TablesTest {

    @Test
    void theTableOfStep10OfStrategy1IsUsedAndTheEarlierOneOnlyWithoutIt(@TempDir Path evaluation) throws IOException {
        Path earlier = Files.createDirectories(evaluation.resolve("full/final")).resolve("mozc__test-A.metrics.tsv");
        Files.createFile(earlier);
        assertEquals(earlier, Strategy2.strategy1Table(evaluation, "mozc", "test-A"));
        Path made = Files.createFile(evaluation.resolve("mozc__test-A.full.metrics.tsv"));
        assertEquals(made, Strategy2.strategy1Table(evaluation, "mozc", "test-A"));
    }
}
