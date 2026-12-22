package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Ports of the main() of eval_mozc.py and eval_anthy.py: convert a kana/kanji TSV and report CER and exact match.
 *
 * <p>With {@code --ms-out FILE} the wall-clock time of every conversion call (from before the call to after it, in
 * milliseconds with 3 decimals, one line per sample in the order of the samples) is written to FILE. For Mozc the
 * call includes the reset of the session; for Anthy it is the conversion of one sentence in the same process.
 */
public final class EvalTsv {
    private EvalTsv() {}

    /** The loop and report shared by both programs. Returns the exit status. */
    public static int evaluate(Options o, SampleConverter converter, PrintStream out, PrintStream err,
            After after) throws IOException {
        double totalCer = 0.0;
        int exact = 0;
        int n = 0;
        List<Sample> rows = new ArrayList<>();
        StringBuilder times = new StringBuilder();
        for (String line : Py.readLines(o.tsv)) {
            int tab = line.indexOf('\t');
            if (tab < 0) {
                continue;
            }
            String kana = Py.strip(line.substring(0, tab));
            String expected = Py.strip(line.substring(tab + 1));
            if (kana.isEmpty() || expected.isEmpty()) {
                continue;
            }
            long started = System.nanoTime();
            String hypothesis = converter.convert(kana);
            times.append(Py.fixed((System.nanoTime() - started) / 1.0e6, 3)).append('\n');
            double c = Py.cer(hypothesis, expected);
            totalCer += c;
            if (hypothesis.equals(expected)) {
                exact++;
            }
            rows.add(new Sample(kana, expected, hypothesis, c));
            n++;
            if (o.limit != null && o.limit != 0 && n >= o.limit) {
                break;
            }
        }
        after.run();
        if (o.msOut != null) {
            Files.write(Path.of(o.msOut), times.toString().getBytes(StandardCharsets.UTF_8));
        }
        return report(o, totalCer, exact, n, rows, out, err);
    }

    /**
     * Parses {@code tsv [--limit N] [--output F] [--ms-out F] [--socket S]} like argparse (also
     * {@code --opt=value} and unique prefixes). {@code --socket} is accepted only when {@code withSocket} is true.
     */
    public static Options parse(String[] args, boolean withSocket) {
        List<String> longs = new ArrayList<>(List.of("--limit", "--output", "--ms-out"));
        if (withSocket) {
            longs.add("--socket");
        }
        Options o = new Options();
        boolean positionalOnly = false;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (!positionalOnly && a.equals("--")) {
                positionalOnly = true;
            } else if (!positionalOnly && a.startsWith("--")) {
                String key = a;
                String value = null;
                int eq = a.indexOf('=');
                if (eq >= 0) {
                    key = a.substring(0, eq);
                    value = a.substring(eq + 1);
                }
                String full = null;
                if (longs.contains(key)) {
                    full = key;
                } else {
                    List<String> hits = new ArrayList<>();
                    for (String l : longs) {
                        if (l.startsWith(key)) {
                            hits.add(l);
                        }
                    }
                    if (hits.size() == 1) {
                        full = hits.get(0);
                    }
                }
                if (full == null) {
                    throw new IllegalArgumentException("unrecognized arguments: " + a);
                }
                if (value == null) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("expected one argument: " + full);
                    }
                    value = args[++i];
                }
                switch (full) {
                    case "--limit" -> o.limit = Integer.parseInt(Py.strip(value));
                    case "--output" -> o.output = value;
                    case "--ms-out" -> o.msOut = value;
                    default -> o.socket = value;
                }
            } else if (o.tsv == null) {
                o.tsv = a;
            } else {
                throw new IllegalArgumentException("unrecognized arguments: " + a);
            }
        }
        if (o.tsv == null) {
            throw new IllegalArgumentException("the following arguments are required: tsv");
        }
        return o;
    }

    /** Prints the summary (and writes the per-pair file); returns 1 if there were no samples, else 0. */
    private static int report(Options o, double totalCer, int exact, int n, List<Sample> rows, PrintStream out,
            PrintStream err) throws IOException {
        if (n == 0) {
            err.print("No samples found.\n");
            return 1;
        }
        out.print("Samples:     " + n + "\n");
        out.print("CER:         " + Py.fixed(totalCer / n * 100, 2) + "%\n");
        out.print("Exact Match: " + Py.fixed((double) exact / n * 100, 2) + "%\n");
        if (o.output != null) {
            StringBuilder b = new StringBuilder("kana\tref\thyp\tcer\n");
            for (Sample s : rows) {
                b.append(s.kana()).append('\t').append(s.expected()).append('\t').append(s.hypothesis()).append('\t')
                        .append(Py.fixed(s.cer(), 6)).append('\n');
            }
            Files.write(Path.of(o.output), b.toString().getBytes(StandardCharsets.UTF_8));
            out.print("Per-pair results saved: " + o.output + "\n");
        }
        return 0;
    }

    /** The options of the argparse parsers of both programs. */
    public static final class Options {
        /** Path of the input TSV (kana, tab, expected text); required. */
        public String tsv;
        /** Maximum number of samples to convert; null or 0 means no limit. */
        public Integer limit;
        /** Mozc socket path (only parsed for the Mozc program); null if not given. */
        public String socket;
        /** File that gets the per-pair results (kana, reference, hypothesis, CER); null for none. */
        public String output;
        /** File that gets the wall-clock milliseconds of every conversion, one line per sample (optional). */
        public String msOut;
    }

    /** What one conversion needs per sample (the mozc one also resets its session). */
    @FunctionalInterface
    public interface SampleConverter {
        String convert(String kana) throws IOException;
    }

    /** Runs after the loop and before the report (eval_mozc.py deletes its session there). */
    @FunctionalInterface
    public interface After {
        void run() throws IOException;
    }

    /** One converted sample with its character error rate. */
    private record Sample(String kana, String expected, String hypothesis, double cer) {}
}
