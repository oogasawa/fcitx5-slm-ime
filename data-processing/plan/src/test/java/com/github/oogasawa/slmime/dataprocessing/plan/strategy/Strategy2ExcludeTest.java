package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The directory of the excluded samples is made so that a run that ended in the middle can be run again. */
class Strategy2ExcludeTest {

    @Test
    void rowsOfASampleAreNotAddedTwiceWhenTheRunEndedBeforeTheMark(@TempDir Path dir) throws IOException {
        Path sample = dir.resolve("sample1");
        Path exclude = dir.resolve("exclude");
        Files.createDirectories(sample);
        Files.createDirectories(exclude);
        Files.writeString(sample.resolve("wiki_0000001.tsv"), "x\ty\n", StandardCharsets.UTF_8);
        Files.writeString(sample.resolve("provenance.tsv"), "chunk\tpage\nwiki_0000001\t1\nwiki_0000001\t2\n",
                StandardCharsets.UTF_8);
        Strategy2.addToExclude(exclude, sample);
        // the run ended after the rows were written and before the mark was made
        Files.delete(exclude.resolve(".added_sample1"));
        Strategy2.addToExclude(exclude, sample);
        assertEquals("chunk\tpage\nwiki_0000001\t1\nwiki_0000001\t2\n",
                Files.readString(exclude.resolve("provenance.tsv"), StandardCharsets.UTF_8));
        assertEquals(true, Files.exists(exclude.resolve(".added_sample1")));
    }
}
