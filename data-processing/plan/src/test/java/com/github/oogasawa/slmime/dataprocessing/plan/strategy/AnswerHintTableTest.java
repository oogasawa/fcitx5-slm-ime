package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnswerHintTableTest {

    @Test
    void keepsTheWordsOfTheCorrectTextsOnly(@TempDir Path dir) throws IOException {
        Path table = dir.resolve("table.tsv");
        Files.writeString(table, "# comment\nいでんけん\t遺伝研\nけんきゅうじょ\t研究所\nとうきょうと\t東京都\n");
        Path first = dir.resolve("a.tsv");
        Files.writeString(first, "文脈\u001fいでんけんに\t遺伝|研|に\n");
        Path second = dir.resolve("b.tsv");
        Files.writeString(second, "とうきょうと\t東京都\n");
        Path out = dir.resolve("out.tsv");

        int written = AnswerHintTable.write(table, List.of(first, second), out);

        assertEquals(2, written);
        assertEquals("いでんけん\t遺伝研\nとうきょうと\t東京都\n", Files.readString(out));
    }
}
