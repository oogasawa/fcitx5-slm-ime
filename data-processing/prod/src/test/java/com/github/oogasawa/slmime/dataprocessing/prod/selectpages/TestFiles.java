package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assertions;

/** The test resources: files made by Python (pyarrow and the original programs) and their expected outputs. */
final class TestFiles {

    private TestFiles() {
    }

    static Path resource(String name) {
        try {
            return Path.of(TestFiles.class.getResource("/selectpages/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        }
    }

    /** Asserts that the two directories have the same file names and the same bytes in every file. */
    static void assertSameTree(Path expected, Path actual) throws IOException {
        List<String> a;
        List<String> b;
        try (Stream<Path> s = Files.list(expected); Stream<Path> t = Files.list(actual)) {
            a = s.map(p -> p.getFileName().toString()).sorted().toList();
            b = t.map(p -> p.getFileName().toString()).sorted().toList();
        }
        Assertions.assertEquals(a, b, "file names");
        for (String n : a) {
            Assertions.assertArrayEquals(Files.readAllBytes(expected.resolve(n)), Files.readAllBytes(actual.resolve(n)),
                    "bytes of " + n);
        }
    }
}
