package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.prod.evalprep.PyText;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Expected files were written by the Python programs (split_eval.py, drop_eval_sentences.py, make_cut_tests.py). */
class EvalPrepOpsTest {

    @TempDir
    Path tmp;

    private static Path resource(String name) {
        try {
            return Path.of(EvalPrepOpsTest.class.getResource("/" + name).toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String run(java.util.function.Consumer<PrintStream> body) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(buf, true, StandardCharsets.UTF_8);
        body.accept(ps);
        return buf.toString(StandardCharsets.UTF_8);
    }

    private static List<String> names(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            List<String> l = new ArrayList<>(s.map(p -> p.getFileName().toString()).toList());
            l.sort(PyText.CODE_POINT_ORDER);
            return l;
        }
    }

    @Test
    void splitOfMatchesPython() throws Exception {
        List<String> lines = Files.readAllLines(resource("split-eval/split_of.tsv"));
        assertTrue(lines.size() > 40);
        for (String line : lines) {
            String[] c = line.split("\t", -1);
            String name = c[0];
            assertEquals(c[1], SplitEvalOp.splitOf(name, 1, 1), name);
            assertEquals(c[2], SplitEvalOp.splitOf(name, 10, 20), name);
            assertEquals(c[3], SplitEvalOp.splitOf(name, 0, 0), name);
            assertEquals(c[4], SplitEvalOp.splitOf(name, 50, 50), name);
        }
    }

    @Test
    void splitEvalMatchesPython() throws Exception {
        Path w = tmp.resolve("W");
        Files.createDirectories(w.resolve("wiki_input"));
        Files.createDirectories(w.resolve("eval/wiki_input"));
        Files.createDirectories(w.resolve("wiki_input_ends05"));
        int selectedExpected = 0;
        for (int i = 0; i < 400; i++) {
            for (String suf : List.of("0", "5", "3")) {
                String n = String.format("wiki_%03d%s.tsv", i, suf);
                Files.writeString(w.resolve("wiki_input/" + n), "h\nあ\tい\t" + n + "\n");
            }
        }
        for (String n : List.of("wiki_abc0.tsv", "wiki_Z5.tsv", "fw_00005.tsv", "x.txt")) {
            Files.writeString(w.resolve("wiki_input/" + n), "h\nあ\tい\t" + n + "\n");
        }
        String out = run(ps -> {
            try {
                SplitEvalOp.run(w.toString(), ps);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        List<String> expected = Files.readAllLines(resource("split-eval/expected.txt"));
        assertEquals(expected.get(0) + "\n", out);
        assertEquals(expected.subList(1, expected.size()), names(w.resolve("eval/wiki_input")));
        assertEquals(795, names(w.resolve("wiki_input_ends05")).size());
        Path link = w.resolve("wiki_input_ends05/wiki_0000.tsv");
        assertTrue(Files.isSymbolicLink(link));
        assertEquals(Path.of(w + "/wiki_input/wiki_0000.tsv"), Files.readSymbolicLink(link));
    }

    @Test
    void dropEvalSentencesMatchesPython() throws Exception {
        Path out = tmp.resolve("out");
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        String stdout = run(ps -> {
            try {
                int rc = DropEvalSentencesOp.run(new String[] {
                    resource("drop-eval-sentences/ew").toString(), resource("drop-eval-sentences/ef").toString(),
                    resource("drop-eval-sentences/in1").toString(), resource("drop-eval-sentences/in2").toString(),
                    out.toString()}, ps, new PrintStream(err));
                assertEquals(0, rc);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertEquals(Files.readString(resource("drop-eval-sentences/expected_stdout.txt")), stdout);
        Path exp = resource("drop-eval-sentences/expected");
        assertEquals(names(exp), names(out));
        for (String n : names(exp)) {
            assertTrue(java.util.Arrays.equals(Files.readAllBytes(exp.resolve(n)), Files.readAllBytes(out.resolve(n))), n);
        }
    }

    @Test
    void dropEvalSentencesRefusesToOverwrite() throws Exception {
        Path out = tmp.resolve("out2");
        Files.createDirectories(out);
        Files.writeString(out.resolve("wiki_0002.tsv"), "x");
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int[] rc = new int[1];
        run(ps -> {
            try {
                rc[0] = DropEvalSentencesOp.run(new String[] {
                    resource("drop-eval-sentences/ew").toString(), resource("drop-eval-sentences/ef").toString(),
                    resource("drop-eval-sentences/in1").toString(), out.toString()}, ps, new PrintStream(err));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertEquals(2, rc[0]);
        assertEquals("x", Files.readString(out.resolve("wiki_0002.tsv")));
    }

    @Test
    void makeCutTestsMatchesPython() throws Exception {
        for (int every : new int[] {3, 2, 1}) {
            Path out = tmp.resolve("cut" + every);
            String stdout = run(ps -> {
                try {
                    MakeCutTestsOp.run(resource("make-cut-tests/test.tsv").toString(), out.toString(), every, ps);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
            Path exp = resource("make-cut-tests/expected_" + every);
            int kept = Files.readAllLines(exp.resolve("with_context.tsv")).size();
            assertEquals(kept + " rows in each of 3 files under " + out + "\n", stdout);
            for (String n : List.of("with_context.tsv", "empty_context.tsv", "reading_only.tsv")) {
                assertTrue(java.util.Arrays.equals(Files.readAllBytes(exp.resolve(n)), Files.readAllBytes(out.resolve(n))),
                        every + "/" + n);
            }
        }
    }

    @Test
    void codePointOrderPutsSupplementaryAfterBmp() {
        // UTF-16 order would put the surrogate pair (U+1F600) before U+FFFF
        assertTrue("￿".compareTo("😀") > 0);
        assertTrue(PyText.compareCodePoints("￿", "😀") < 0);
        assertTrue(PyText.compareCodePoints("ab", "abc") < 0);
    }

    @Test
    void splitEvalCanBeRunAgain() throws Exception {
        Path w = tmp.resolve("W2");
        Files.createDirectories(w.resolve("wiki_input"));
        Files.createDirectories(w.resolve("eval/wiki_input"));
        Files.createDirectories(w.resolve("wiki_input_ends05"));
        for (int i = 0; i < 40; i++) {
            Files.writeString(w.resolve(String.format("wiki_input/wiki_%03d0.tsv", i)), "h\nあ\tい\n");
        }
        String first = run(ps -> {
            try {
                SplitEvalOp.run(w.toString(), ps);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        String second = run(ps -> {
            try {
                SplitEvalOp.run(w.toString(), ps);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        assertEquals(first, second);
    }
}
