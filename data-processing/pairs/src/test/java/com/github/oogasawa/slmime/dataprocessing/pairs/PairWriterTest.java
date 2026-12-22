package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link PairWriter}. */
class PairWriterTest {

    @TempDir
    Path dir;

    /** The number of descriptors of this process that are open on a file. */
    private static long openOn(Path file) throws IOException {
        try (Stream<Path> fds = Files.list(Path.of("/proc/self/fd"))) {
            return fds.filter(fd -> {
                try {
                    return Files.readSymbolicLink(fd).equals(file.toRealPath());
                } catch (IOException e) {
                    return false;
                }
            }).count();
        }
    }

    @Test
    void openingAnotherFileClosesThePreviousOne() throws IOException {
        Path first = dir.resolve("first.tsv");
        Path second = dir.resolve("second.tsv");
        PairWriter writer = new PairWriter();
        writer.openOutput(first.toString());
        writer.openOutput(second.toString());
        try {
            assertEquals(0, openOn(first));
        } finally {
            writer.closeOutput();
        }
    }
}
