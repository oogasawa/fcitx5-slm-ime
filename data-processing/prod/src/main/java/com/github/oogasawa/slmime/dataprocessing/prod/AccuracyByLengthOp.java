package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength.PyText;

import java.io.IOException;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java version of {@code eval/accuracy_by_length.py}: per system and per band of reading lengths, the mean number of
 * places to correct per sentence and the share of sentences with nothing to correct.
 * Arguments: {@code PER_SENTENCE.tsv [--fold]}. The table goes to standard output (UTF-8, "\n").
 */
public final class AccuracyByLengthOp implements Operation {

    private static final long[][] BANDS = {{20, 29}, {30, 39}, {40, 49}, {50, 59}, {60, 1_000_000_000L}};

    @Override public String name() { return "accuracy-by-length"; }

    @Override public String usage() {
        return "PER_SENTENCE.tsv [--fold]  reads the per-sentence tsv of compare_cut, writes the table by reading length to stdout";
    }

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

    /** Number of opcodes other than equal (Python: places()). */
    static int places(String reference, String output) {
        int n = 0;
        for (PySequenceMatcher.Opcode op : PySequenceMatcher.ofStrings(reference, output, false).getOpcodes()) {
            if (!op.tag().equals("equal")) n++;
        }
        return n;
    }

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
        for (String name : names) stats.put(name, new long[BANDS.length][3]);

        for (String[] row : rows) {
            // Python: row[1], row[2] raise IndexError for a short row
            if (row.length < 3) throw new IllegalStateException("row has fewer than 3 columns");
            String reading = row[1];
            String reference = row[2].replace("|", "");
            long len = reading.codePointCount(0, reading.length());
            int band = -1;
            for (int i = 0; i < BANDS.length; i++) {
                if (BANDS[i][0] <= len && len <= BANDS[i][1]) { band = i; break; }
            }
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
        for (int i = 0; i < BANDS.length; i++) {
            String label = BANDS[i][1] > 100_000_000L ? BANDS[i][0] + "+" : BANDS[i][0] + "-" + BANDS[i][1];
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

    /** Python {@code format(x, '.Nf')}: the exact binary value rounded half to even. */
    static String fixed(double x, int digits) {
        return new BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }
}
