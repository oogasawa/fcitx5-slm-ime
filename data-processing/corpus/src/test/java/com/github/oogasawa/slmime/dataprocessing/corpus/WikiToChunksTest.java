package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link WikiToChunks}. */
class WikiToChunksTest {

    @TempDir
    Path dir;

    @Test
    void aStrideOfZeroIsRefusedWithAnExplanation() throws IOException {
        Path input = dir.resolve("in.tsv");
        Files.writeString(input, "title\t今日は良い天気です。\n");
        assertThrows(IllegalArgumentException.class,
                () -> WikiToChunks.main(new String[] {input.toString(), dir.resolve("out").toString(), "0", "30", "0"}));
    }
}
