package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The collection of the output of Zenzai, with the package directory on this machine. */
class Strategy2CollectTest {

    private static final String INPUT = "[{\"index\":0,\"query\":\"あ\"}]";
    private static final String RESULT = "{\"items\":[{\"outputs\":[{\"text\":\"亜\"}]}]}";

    /** Makes a work directory whose package directory has the output of one input file; returns the input directory. */
    private static Path prepare(Path work, Path root) throws IOException {
        Path pkg = work.resolve("pkg");
        Files.createDirectories(pkg.resolve("out"));
        Files.writeString(pkg.resolve("failed.txt"), "", StandardCharsets.UTF_8);
        Files.writeString(pkg.resolve("out").resolve("test-A-0.json"), RESULT, StandardCharsets.UTF_8);
        Path in = root.resolve("in");
        Files.createDirectories(in);
        Files.writeString(in.resolve("test-A-0.json"), INPUT, StandardCharsets.UTF_8);
        return in;
    }

    @Test
    void collectingTwiceDoesNotFailOnTheFilesOfTheFirstTime(@TempDir Path root) throws Exception {
        Path in = prepare(root.resolve("work"), root);
        Path out = root.resolve("results").resolve("out");
        Strategy2.ZenzaiHost host = Strategy2.zenzaiLocalHost(root.resolve("work"));
        assertEquals(0, Strategy2.zenzaiCollect(host, in, out));
        assertEquals(0, Strategy2.zenzaiCollect(host, in, out));
        assertTrue(Files.exists(out.resolve("test-A-0.json")));
    }

    @Test
    void outputDirectoryGivenAsABareNameKeepsItsCrashTableNextToIt(@TempDir Path root) throws Exception {
        Path in = prepare(root.resolve("work"), root);
        Path out = Path.of("collect-out-" + System.nanoTime());
        Path table = Path.of("crashes.tsv");
        try {
            Strategy2.zenzaiCollect(Strategy2.zenzaiLocalHost(root.resolve("work")), in, out);
            assertTrue(Files.exists(table.toAbsolutePath()));
        } finally {
            Files.deleteIfExists(table);
            for (Path leftover : List.of(out, out.resolveSibling(out + "-raw"))) {
                if (Files.isDirectory(leftover)) {
                    try (Stream<Path> files = Files.walk(leftover)) {
                        for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                            Files.delete(p);
                        }
                    }
                }
            }
        }
    }
}
