package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.ops.BunsetsuRows;
import com.github.oogasawa.slmime.dataprocessing.prod.SampleByLengthOp;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;

/**
 * Strategy 2, following the document "Strategy2の作業手順". Only the making of test-B is written yet; the steps are
 * mocks.
 */
public final class Strategy2 {

    /** The seed of the random choice of rows with which test-B was made on 2026-12-16. */
    public static final long TEST_B_SEED = 20261216L;

    /** test-B is not written if fewer rows than this can be chosen. */
    public static final long TEST_B_MIN_ROWS = 10_000L;

    private Strategy2() {
    }

    /**
     * Mock of the whole of strategy 2.
     */
    public static void run() {
        System.out.println("Strategy 2 was run.");
    }

    /**
     * Writes the FineWeb-2 benchmark test data, test-B, for step 6: rows of the FineWeb-2 benchmark test chunks chosen
     * so that each band of reading length (under 20, 20-29, 30-39, 40-49, 50-59 and 60 or more characters, without
     * {@code |}) has the same share of rows as in test-A. The number of rows is the largest that every band can give.
     * The rows are chosen at random with {@link #TEST_B_SEED} and written in the order of the chunk names and of the
     * lines.
     *
     * <p>When the chunks are the 167 FineWeb-2 chunks {@code fw_0900000_pairs.tsv} to {@code fw_0900166_pairs.tsv}
     * whose readings were written by Gemma 4 and fixed with the dictionary, and {@code testA} is test-A, the file is
     * the same as the published test-B; this is logged.</p>
     *
     * @param fixedTestChunks the directory of the dictionary-fixed bunsetsu data of the FineWeb-2 benchmark test chunks,
     *                        named {@code *_pairs.tsv}
     * @param testA           test-A, whose shares of rows per band are copied
     * @param out             the file to write
     * @param report          where the table of rows per band is printed
     * @return {@code out}
     * @throws IOException           if a file cannot be read or written
     * @throws IllegalStateException if fewer than {@link #TEST_B_MIN_ROWS} rows can be chosen
     */
    public static Path writeTestB(Path fixedTestChunks, Path testA, Path out, PrintStream report) throws IOException {
        int status = new SampleByLengthOp().run(new String[] {testA.toString(), fixedTestChunks.toString(),
            out.toString(), "--seed", Long.toString(TEST_B_SEED), "--min-rows", Long.toString(TEST_B_MIN_ROWS)},
                report);
        if (status != 0) {
            throw new IllegalStateException("Fewer than " + TEST_B_MIN_ROWS + " rows of " + fixedTestChunks
                    + " can be chosen for test-B");
        }
        BunsetsuRows.logIfSame(out, WikipediaDataLayout.TEST_B, WikipediaDataLayout.TEST_B_SHA256);
        return out;
    }
}
