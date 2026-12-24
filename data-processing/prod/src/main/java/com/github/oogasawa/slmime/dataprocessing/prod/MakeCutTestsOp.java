package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.evalprep.PyText;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Java version of {@code eval/make_cut_tests.py}: from a test file of rows {@code context U+001F reading TAB target}
 * it makes three files that differ only in the source: with the context, with an empty context, and the reading alone.
 * They are used to measure how much the context helps the conversion.
 *
 * <p>Arguments: {@code TEST_TSV OUT_DIR [every]}. Every {@code every}-th row is taken (3 by default) and written to
 * {@code with_context.tsv}, {@code empty_context.tsv} and {@code reading_only.tsv} in {@code OUT_DIR}.
 */
public final class MakeCutTestsOp implements Operation {
    /** The separator between the context and the reading in a source (U+001F, the ASCII unit separator). */
    private static final char SEP_CHAR = '\u001f';

    /** Creates the operation; it keeps no state. */
    public MakeCutTestsOp() {
    }

    @Override
    public String name() {
        return "make-cut-tests";
    }

    /**
     * Runs the operation; missing arguments are not checked.
     *
     * @param args {@code TEST_TSV OUT_DIR [every]}
     * @return 0
     * @throws IOException                    when a file cannot be read or written
     * @throws ArrayIndexOutOfBoundsException when fewer than two arguments are given
     * @throws NumberFormatException          when {@code every} is not an integer
     */
    @Override
    public int run(String[] args) throws IOException {
        String testPath = args[0];
        String outDir = args[1];
        int every = args.length > 2 ? Integer.parseInt(args[2]) : 3;
        run(testPath, outDir, every, System.out);
        return 0;
    }

    /**
     * Writes the three cut variants of every {@code every}-th row of the test file; a row whose source has no U+001F
     * separator is skipped. The step counts all rows, including skipped ones, starting with the first row.
     * The default step of the command line, 3, was chosen by hand.
     * Chosen by hand; no measurement is recorded.
     *
     * @param testPath path of the test tsv ({@code context U+001F reading TAB target})
     * @param outDir   directory that receives the three files; it is created when absent
     * @param every    the step between taken rows, 1 or more
     * @param out      receives the one summary line
     * @throws IOException              when a file cannot be read or written
     * @throws IllegalArgumentException when a taken row has no tab
     * @throws ArithmeticException      when {@code every} is 0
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

    @Override
    public String usage() {
        return "TEST_TSV OUT_DIR [every=3]: keeps every EVERY-th row that has a context separator and writes"
                + " with_context.tsv, empty_context.tsv, reading_only.tsv";
    }
}
