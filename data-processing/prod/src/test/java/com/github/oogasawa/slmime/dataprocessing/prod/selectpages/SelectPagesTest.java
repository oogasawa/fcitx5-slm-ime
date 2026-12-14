package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs select_pages on generated pairs and chunks (with CRLF files, skip rows, full-width spaces, rows with different
 * numbers of bunsetsu) and compares the two output files and the summary with what the Python program wrote.
 */
class SelectPagesTest {

    @Test
    void outputsAreThoseOfPython(@TempDir Path tmp) throws IOException {
        Path in = TestFiles.resource("select_in");
        Path out = Files.createDirectories(tmp.resolve("out"));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        new SelectPages(in.resolve("sim/pairs"), in.resolve("newfw"),
                List.of(in.resolve("run_u1/pairs"), in.resolve("run_u12/clean2")), out,
                new PrintStream(stdout, true, StandardCharsets.UTF_8)).run(3);
        Path expected = TestFiles.resource("select_expected");
        for (String name : List.of("select_P.json", "select_pages.tsv")) {
            assertArrayEquals(Files.readAllBytes(expected.resolve(name)), Files.readAllBytes(out.resolve(name)), name);
        }
        assertEquals(Files.readString(expected.resolve("stdout.txt")), stdout.toString(StandardCharsets.UTF_8));
    }
}
