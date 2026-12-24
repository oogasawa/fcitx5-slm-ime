package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Checker;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Segmenter;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.SudachiSegmenter;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.ReadingCleaner;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Java version of {@code prep/clean_readings.py}: checks the reading of every bunsetsu of the {@code *_pairs.tsv}
 * files, corrects what it can, and writes the cleaned files and a log of the changes ({@code changes.tsv}).
 *
 * <p>Arguments as in Python: {@code PAIRS_DIR OUT_DIR --kanjidic F --jmdict F [--checker DIR] [--workers 8]
 * [--limit 0]}, plus {@code --sudachi-dict system.dic} (the Python takes the dictionary of the sudachidict_full
 * package). {@code --checker} is accepted and ignored (the checker is {@code cleanreadings.Checker}). The default of 8
 * workers is that of the Python program. Chosen by hand; no measurement is recorded.
 * A limit of 0 means all files.
 * A rerun keeps the change log of the earlier runs, and logs a chunk cleaned again only once.
 *
 * <p>Differences by design: {@code changes.tsv} is always in the order of the sorted chunk names (the order the Python
 * program gives with {@code --workers 1}); with more workers the Python order is not defined.
 */
public final class CleanReadingsOp implements Operation {
    /** Creates the operation; it keeps no state. */
    public CleanReadingsOp() {
    }

    /**
     * Compares two strings by code point, the order in which Python sorts {@code str}.
     *
     * @param a the first string
     * @param b the second string
     * @return a negative number, zero or a positive number as {@code a} is before, equal to or after {@code b}
     */
    private static int compareCodePoints(String a, String b) {
        int[] x = a.codePoints().toArray();
        int[] y = b.codePoints().toArray();
        return java.util.Arrays.compare(x, y);
    }

    /**
     * Cleans every {@code *_pairs.tsv} file of a directory; the log goes to {@code outDir/changes.tsv}. This is the
     * body of {@code clean_readings.main}.
     *
     * @param pairsDir   the directory of the pair files
     * @param outDir     the directory of the cleaned files; it is created when absent
     * @param kanjidic   the KANJIDIC2 file
     * @param jmdict     the JMdict pair file
     * @param workers    the number of worker threads; values under 1 count as 1
     * @param limit      the number of files to clean, in name order; 0 means all
     * @param segmenters supplies a segmenter; called once per worker thread
     * @param stdout     receives the progress and summary lines
     * @throws Exception when a file cannot be read or written or a worker fails
     */
    public static void execute(Path pairsDir, Path outDir, Path kanjidic, Path jmdict, int workers, int limit,
            Supplier<Segmenter> segmenters, PrintStream stdout) throws Exception {
        List<Path> inputs;
        try (Stream<Path> listing = Files.list(pairsDir)) {
            inputs = listing.filter(p -> p.getFileName().toString().endsWith("_pairs.tsv")).toList();
        }
        execute(inputs, outDir, outDir.resolve("changes.tsv"), kanjidic, jmdict, workers, limit, segmenters, stdout);
    }

    /**
     * As {@link #execute(Path, Path, Path, Path, int, int, Supplier, PrintStream)} for the pair files given, the caller
     * deciding which files and where the log of the changes goes; each file is written to {@code outDir} under its own
     * name. A file gets its final name only after its changes are in the log. Progress is printed every 200 files.
     *
     * @param inputs     the pair files
     * @param outDir     the directory of the cleaned files; it is created when absent
     * @param changes    the change log; it may exist from an earlier run
     * @param kanjidic   the KANJIDIC2 file
     * @param jmdict     the JMdict pair file
     * @param workers    the number of worker threads; values under 1 count as 1
     * @param limit      the number of files to clean, in name order; 0 means all
     * @param segmenters supplies a segmenter; called once per worker thread
     * @param stdout     receives the progress and summary lines
     * @throws Exception when a file cannot be read or written or a worker fails
     */
    public static void execute(List<Path> inputs, Path outDir, Path changes, Path kanjidic, Path jmdict, int workers,
            int limit, Supplier<Segmenter> segmenters, PrintStream stdout) throws Exception {
        Files.createDirectories(outDir);
        List<Path> files = new ArrayList<>(inputs);
        files.sort((a, b) -> compareCodePoints(a.getFileName().toString(), b.getFileName().toString()));
        if (limit != 0) {
            files = files.subList(0, Math.min(limit, files.size()));
        }

        Map<Integer, Set<Checker.Reading>> readings = Checker.loadReadings(kanjidic);
        Map<String, Set<String>> words = Checker.loadWords(jmdict);

        // The log of the earlier runs is kept, except for the chunks cleaned now, which are logged again below.
        Set<String> names = new HashSet<>();
        for (Path in : files) {
            names.add(in.getFileName().toString());
        }
        List<String> kept = keptChanges(changes, names);
        Path keptLog = temporary(changes);
        Files.write(keptLog, kept, StandardCharsets.UTF_8);
        replace(keptLog, changes);
        Map<String, Long> total = new LinkedHashMap<>();
        try (BufferedWriter log = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(changes, StandardOpenOption.APPEND), StandardCharsets.UTF_8))) {
            ThreadLocal<ReadingCleaner> cleaners = ThreadLocal
                    .withInitial(() -> new ReadingCleaner(readings, words, segmenters.get()));
            ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, workers));
            try {
                List<Future<ReadingCleaner.Result>> futures = new ArrayList<>();
                for (Path in : files) {
                    String n = in.getFileName().toString();
                    Path out = outDir.resolve(n);
                    futures.add(pool.submit(() -> cleaners.get().cleanFile(in, temporary(out), n)));
                }
                int done = 0;
                for (Future<ReadingCleaner.Result> f : futures) {
                    ReadingCleaner.Result result = f.get();
                    done++;
                    for (Map.Entry<String, Long> e : result.counts().entrySet()) {
                        total.merge(e.getKey(), e.getValue(), Long::sum);
                    }
                    for (ReadingCleaner.Change c : result.changes()) {
                        log.write(c.line());
                    }
                    // The changes are in the log before the chunk gets its final name: a rerun after a stop cleans
                    // (and logs) again every chunk without its final name, so no change of the others is missing.
                    log.flush();
                    Path out = outDir.resolve(files.get(done - 1).getFileName());
                    replace(temporary(out), out);
                    if (done % 200 == 0) {
                        stdout.print(done + " of " + futures.size() + " chunks\n");
                        stdout.flush();
                    }
                }
            } finally {
                pool.shutdownNow();
            }
        }
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, Long> e : total.entrySet()) {
            pairs.add(e.getKey() + "=" + e.getValue());
        }
        stdout.print(String.join(" ", pairs) + "\n");
        if (total.getOrDefault("bunsetsu", 0L) != 0) {
            long bunsetsu = total.get("bunsetsu");
            long ng = total.get("ng");
            stdout.print("ng " + fixed((double) (100 * ng) / bunsetsu, 2) + " % of the bunsetsu; fixed "
                    + fixed((double) (100 * total.get("fixed")) / Math.max(1, ng), 1) + " % of them; rows skipped "
                    + fixed((double) (100 * total.get("rows_skipped")) / total.get("rows"), 2) + " %\n");
        }
        stdout.flush();
    }

    /**
     * Formats a number as Python {@code format(x, ".Nf")} does: round half even on the exact binary value.
     *
     * @param value  the value; it must be finite
     * @param digits the number of digits after the decimal point
     * @return the formatted number
     */
    private static String fixed(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }

    /**
     * Reads the lines of an earlier change log, without those of the chunks that are cleaned again.
     *
     * @param changes the change log; it may not exist
     * @param cleaned the names of the chunks that are cleaned now
     * @return the lines to keep, without line ends
     * @throws IOException if the log cannot be read
     */
    private static List<String> keptChanges(Path changes, Set<String> cleaned) throws IOException {
        List<String> kept = new ArrayList<>();
        if (!Files.exists(changes)) {
            return kept;
        }
        for (String line : Files.readAllLines(changes, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (!cleaned.contains(tab < 0 ? line : line.substring(0, tab))) {
                kept.add(line);
            }
        }
        return kept;
    }

    @Override
    public String name() {
        return "clean-readings";
    }

    /**
     * Reads the value of an integer option.
     *
     * @param option the name of the option, for the message
     * @param value  the text given
     * @return the integer
     * @throws IllegalArgumentException if {@code value} is not an integer
     */
    private static int parseInt(String option, String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("argument " + option + ": invalid int value: '" + value + "'", e);
        }
    }

    /**
     * Moves a finished file to its final name, atomically and over an earlier one.
     *
     * @param finished the temporary file
     * @param to       the final name
     * @throws IOException when the file cannot be moved
     */
    private static void replace(Path finished, Path to) throws IOException {
        Files.move(finished, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Parses the arguments, loads the Sudachi dictionary and cleans the directory.
     *
     * @param args see {@link #usage()}
     * @return 0 on success, 2 (with a message on standard error) when the arguments are wrong
     * @throws Exception when the cleaning fails
     */
    @Override
    public int run(String[] args) throws Exception {
        List<String> positional = new ArrayList<>();
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--")) {
                String key = a;
                String value;
                int eq = a.indexOf('=');
                if (eq > 0) {
                    key = a.substring(0, eq);
                    value = a.substring(eq + 1);
                } else if (i + 1 < args.length) {
                    value = args[++i];
                } else {
                    return usageError("expected one argument: " + a);
                }
                if (!List.of("--kanjidic", "--jmdict", "--checker", "--workers", "--limit", "--sudachi-dict")
                        .contains(key)) {
                    return usageError("unrecognized arguments: " + a);
                }
                options.put(key, value);
            } else {
                positional.add(a);
            }
        }
        if (positional.size() != 2) {
            return usageError("expected PAIRS_DIR OUT_DIR");
        }
        for (String required : List.of("--kanjidic", "--jmdict", "--sudachi-dict")) {
            if (!options.containsKey(required)) {
                return usageError("the following arguments are required: " + required);
            }
        }
        int workers;
        int limit;
        try {
            workers = parseInt("--workers", options.getOrDefault("--workers", "8"));
            limit = parseInt("--limit", options.getOrDefault("--limit", "0"));
        } catch (IllegalArgumentException e) {
            return usageError(e.getMessage());
        }
        Path pairsDir = Path.of(positional.get(0));
        Path outDir = Path.of(positional.get(1));

        PrintStream stdout = new PrintStream(System.out, false, StandardCharsets.UTF_8);
        try (SudachiSegmenter.Loaded dictionary = new SudachiSegmenter.Loaded(Path.of(options.get("--sudachi-dict")))) {
            execute(pairsDir, outDir, Path.of(options.get("--kanjidic")), Path.of(options.get("--jmdict")), workers,
                    limit, dictionary::newSegmenter, stdout);
        }
        return 0;
    }

    /**
     * Returns the name a file has until it is finished.
     *
     * @param file the final name
     * @return the name with {@code .tmp} appended
     */
    private static Path temporary(Path file) {
        return file.resolveSibling(file.getFileName() + ".tmp");
    }

    @Override
    public String usage() {
        return "PAIRS_DIR OUT_DIR --kanjidic kanjidic2.xml.gz --jmdict jmdict_pairs.tsv --sudachi-dict system.dic"
                + " [--checker DIR] [--workers 8] [--limit 0]";
    }

    /**
     * Prints the usage and the message on standard error.
     *
     * @param message what is wrong with the arguments
     * @return 2, the exit status of a usage error
     */
    private static int usageError(String message) {
        System.err.println("usage: clean-readings " + new CleanReadingsOp().usage());
        System.err.println("clean-readings: error: " + message);
        return 2;
    }
}
