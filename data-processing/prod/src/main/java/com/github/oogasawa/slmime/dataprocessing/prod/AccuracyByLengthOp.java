package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength.PyText;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java version of {@code eval/accuracy_by_length.py}: per system and per band of reading lengths (see
 * {@link ReadingBands}), the mean number of places to correct per sentence and the share of sentences with nothing to
 * correct.
 *
 * <p>Arguments: {@code PER_SENTENCE.tsv [--fold]}. The first line of the file is a header; the columns are a first
 * column that is not used, the reading, the reference, and one column per system. The table goes to standard output
 * (UTF-8, lines ended by "\n"). With {@code --fold} the reference and the outputs are folded (NFKC, quotation marks,
 * commas and full stops) before they are compared.
 */
public final class AccuracyByLengthOp implements Operation {
    /** Creates the operation; it keeps no state. */
    public AccuracyByLengthOp() {
    }

    /**
     * Formats a number as Python {@code format(x, '.Nf')} does: the exact binary value rounded half to even.
     *
     * @param x      the value; it must be finite
     * @param digits the number of digits after the decimal point
     * @return the formatted number
     */
    static String fixed(double x, int digits) {
        return ReadingBands.fixed(x, digits);
    }

    @Override public String name() { return "accuracy-by-length"; }

    /**
     * Counts the opcodes other than {@code equal} between the two texts (Python: {@code places()}).
     *
     * @param reference the correct text without bunsetsu marks
     * @param output    the converted text without bunsetsu marks
     * @return the number of places to correct
     */
    static int places(String reference, String output) {
        return ReadingBands.places(reference, output);
    }

    /**
     * Runs the operation and prints the table to standard output.
     *
     * @param args {@code PER_SENTENCE.tsv [--fold]}
     * @return 0
     * @throws Exception when the file cannot be read or is malformed
     */
    @Override
    public int run(String[] args) throws Exception {
        PrintStream out = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), false, "UTF-8");
        try {
            run(args, out);
        } finally {
            out.flush();
        }
        return 0;
    }

    /**
     * Reads the per-sentence table and prints the table by reading length to {@code out}. Each cell holds the mean
     * number of places, the share of clean sentences in percent and the number of sentences; a band without sentences
     * shows zeros. Readings under 20 code points are not counted.
     *
     * @param args {@code PER_SENTENCE.tsv [--fold]}; other arguments are ignored
     * @param out  receives the table
     * @throws IOException              when the file cannot be read
     * @throws IllegalArgumentException when the file name is missing
     * @throws IllegalStateException    when a data row has fewer than 3 columns
     */
    public void run(String[] args, PrintStream out) throws IOException {
        // Python: sys.argv[1] raises IndexError when absent
        if (args.length < 1) throw new IllegalArgumentException("missing PER_SENTENCE.tsv");
        Path path = Path.of(args[0]);
        boolean folded = false;
        for (int i = 1; i < args.length; i++) if (args[i].equals("--fold")) folded = true;

        List<String> lines = PyText.readLines(path);
        String[] header = lines.isEmpty() ? new String[] {""} : PyText.split(PyText.rstripNewline(lines.get(0)), '\t');
        List<String[]> rows = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) rows.add(PyText.split(PyText.rstripNewline(lines.get(i)), '\t'));
        List<String> names = new ArrayList<>();
        for (int i = 3; i < header.length; i++) names.add(header[i]);

        Map<String, long[][]> stats = new LinkedHashMap<>();
        for (String name : names) stats.put(name, new long[ReadingBands.count()][3]);

        for (String[] row : rows) {
            // Python: row[1], row[2] raise IndexError for a short row
            if (row.length < 3) throw new IllegalStateException("row has fewer than 3 columns");
            String reading = row[1];
            String reference = row[2].replace("|", "");
            long len = reading.codePointCount(0, reading.length());
            int band = ReadingBands.bandOf(len);
            if (band < 0) continue;
            int cols = row.length - 3;
            for (int c = 0; c < Math.min(names.size(), cols); c++) {
                String name = names.get(c);
                String output = row[3 + c].replace("|", "");
                String ref = reference;
                if (folded) {
                    ref = PyText.fold(ref);
                    output = PyText.fold(output);
                }
                int n = places(ref, output);
                long[] s = stats.get(name)[band];
                s[0] += 1;
                s[1] += n;
                s[2] += n == 0 ? 1 : 0;
            }
        }
        StringBuilder sb = new StringBuilder("band      ");
        for (String name : names) sb.append(PyText.padLeft(name, 24));
        sb.append('\n');
        for (int i = 0; i < ReadingBands.count(); i++) {
            String label = ReadingBands.label(i);
            sb.append(PyText.padRight(label, 10));
            for (String name : names) {
                long[] s = stats.get(name)[i];
                double n = Math.max(s[0], 1);
                double mean = (double) s[1] / n;
                double share = (double) s[2] / n * 100;
                String cell = fixed(mean, 2) + " / " + fixed(share, 1) + "% (" + s[0] + ")";
                sb.append(PyText.padLeft(cell, 24));
            }
            sb.append('\n');
        }
        out.print(sb);
    }

    @Override public String usage() {
        return "PER_SENTENCE.tsv [--fold]  reads the per-sentence tsv of compare_cut,"
                + " writes the table by reading length to stdout";
    }
}
