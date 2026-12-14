package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Expected values in helpers.expected.tsv and newlines.expected.tsv come from running the Python programs. */
class PyHelpersTest {

    private static List<String[]> cases(String kind) throws IOException {
        return Res.lines("helpers.expected.tsv").stream().map(l -> l.split("\t", -1)).filter(p -> p[0].equals(kind)).toList();
    }

    @Test void foldMatchesPython() throws IOException {
        for (String[] c : cases("fold")) {
            assertEquals(c[2], Comparison.fold(c[1]), c[1]);
        }
    }

    @Test void runsMatchPython() throws IOException {
        for (String[] c : cases("runs")) {
            String got = Comparison.runs(c[1]).stream().map(r -> (r.kana() ? "K:" : "O:") + r.text())
                    .collect(java.util.stream.Collectors.joining("|"));
            assertEquals(c[2], got, c[1]);
        }
    }

    @Test void editDistanceMatchesPython() throws IOException {
        for (String[] c : cases("edit")) {
            assertEquals(Integer.parseInt(c[3]), Py.editDistance(c[1], c[2]), c[1] + "/" + c[2]);
        }
    }

    @Test void fixedFormatMatchesPython() throws IOException {
        for (String[] c : cases("fixed2")) {
            assertEquals(c[2], Py.fixed(Double.parseDouble(c[1]), 2), c[1]);
        }
        for (String[] c : cases("fixed1")) {
            assertEquals(c[2], Py.fixed(Double.parseDouble(c[1]), 1), c[1]);
        }
        for (String[] c : cases("fixed6")) {
            assertEquals(c[2], Py.fixed(Double.parseDouble(c[1]), 6), c[1]);
        }
    }

    @Test void cerMatchesPython() throws IOException {
        for (String[] c : cases("cer")) {
            assertEquals(Double.parseDouble(c[3]), Py.cer(c[1], c[2]), c[1] + "/" + c[2]);
        }
    }

    @Test void stripMatchesPython() throws IOException {
        for (String[] c : cases("strip")) {
            assertEquals(c[2], Py.strip(c[1]), "case " + c[1].codePoints().boxed().toList());
        }
    }

    @Test void universalNewlinesMatchPython() throws IOException {
        List<String> got = Py.readLines(Res.str("newlines.input.bin"));
        assertEquals(Res.lines("newlines.expected.tsv"), got);
    }

    @Test void invalidUtf8IsAnError(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
        Path f = dir.resolve("bad.tsv");
        Files.write(f, new byte[] {'a', (byte) 0xff, '\n'});
        org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> Py.readLines(f.toString()));
    }
}
