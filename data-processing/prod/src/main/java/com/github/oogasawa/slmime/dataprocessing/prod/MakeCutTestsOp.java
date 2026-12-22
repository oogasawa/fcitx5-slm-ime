package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.evalprep.PyText;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** Java version of {@code eval/make_cut_tests.py}. */
public final class MakeCutTestsOp implements Operation {

    private static final char SEP_CHAR = '\u001f';

    @Override
    public String name() {
        return "make-cut-tests";
    }

    @Override
    public String usage() {
        return "TEST_TSV OUT_DIR [every=3]: keeps every EVERY-th row that has a context separator and writes"
                + " with_context.tsv, empty_context.tsv, reading_only.tsv";
    }

    @Override
    public int run(String[] args) throws IOException {
        String testPath = args[0];
        String outDir = args[1];
        int every = args.length > 2 ? Integer.parseInt(args[2]) : 3;
        run(testPath, outDir, every, System.out);
        return 0;
    }

    /**
     * Writes the three cut variants of every {@code every}-th row of the test file; a row whose source has no
     * U+001F separator is skipped.
     *
     * @param testPath path of the test tsv ({@code context U+001F reading TAB target})
     * @param outDir   directory that receives the three files
     * @param every    the step between kept rows
     * @param out      receives the one summary line
     * @throws IOException when a file cannot be read or written
     */
    public static void run(String testPath, String outDir, int every, PrintStream out) throws IOException {
        Files.createDirectories(Path.of(outDir));
        int kept = 0;
        try (BufferedWriter withContext = PyText.create(Path.of(outDir, "with_context.tsv"));
             BufferedWriter emptyContext = PyText.create(Path.of(outDir, "empty_context.tsv"));
             BufferedWriter readingOnly = PyText.create(Path.of(outDir, "reading_only.tsv"));
             PyText.Lines lines = PyText.open(Path.of(testPath))) {
            int index = 0;
            String line;
            while ((line = lines.next()) != null) {
                if (index++ % every != 0) {
                    continue;
                }
                String stripped = PyText.rstripNewlines(line);
                int tab = stripped.indexOf('\t');
                if (tab < 0) {
                    throw new IllegalArgumentException("not enough values to unpack (expected 2, got 1): " + stripped);
                }
                String source = stripped.substring(0, tab);
                String target = stripped.substring(tab + 1);
                int sep = source.indexOf(SEP_CHAR);
                if (sep < 0) {
                    continue;
                }
                String reading = source.substring(sep + 1);
                withContext.write(source + "\t" + target + "\n");
                emptyContext.write(SEP_CHAR + reading + "\t" + target + "\n");
                readingOnly.write(reading + "\t" + target + "\n");
                kept++;
            }
        }
        out.print(kept + " rows in each of 3 files under " + outDir + "\n");
        out.flush();
    }
}
