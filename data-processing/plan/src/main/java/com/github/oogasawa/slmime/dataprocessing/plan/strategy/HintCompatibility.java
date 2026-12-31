package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.prod.EngineRequestsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.LooseScoring;
import com.github.oogasawa.slmime.dataprocessing.prod.ReadingBands;
import com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength.PyText;
import com.github.oogasawa.slmime.dataprocessing.prod.engineeval.EngineEvaluation;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Measures how the way hints are given to the model changes the conversion of the C++ engine of version 4.
 * Every variant is one model, run with or without a table of hint
 * words and with a number of hints at most; all variants convert every row of test-A and test-B and are scored
 * with {@link EngineEvaluation}, so the rows of a metrics table are those of step 10. Two variants are then compared
 * row by row: how many rows change, how accurate each is on the rows that change, and some examples.
 *
 * <p>The commands are:
 * <ul>
 * <li>{@code hint-compat ROOT CONVERSION_DUMP}: the model {@code strategy2-v2}, trained without hints, run by the
 *     engine of version 4 without hints and with the table of {@code ROOT/dictionaries/hard_words2b_jmed.tsv},
 *     compared with the earlier run of the engine of version 2 ({@code ROOT/evaluation/strategy2/}). The results are
 *     in {@code ROOT/evaluation/hint-compat/}.</li>
 * <li>{@code hint-most ROOT CONVERSION_DUMP}: the model {@code strategy2-v4}, trained with at most 4 hints, run
 *     without hints, with at most 4 and with at most 10. The results are in {@code ROOT/evaluation/hint-compat/}.</li>
 * <li>{@code hint-v4 ROOT CONVERSION_DUMP}: the model {@code strategy1-v4}, trained with hints, run without hints and
 *     with the words of the hard-word table that occur in the correct texts, compared with the earlier run of
 *     {@code strategy1-v2} ({@code ROOT/evaluation/full/}). The results are in {@code ROOT/evaluation/strategy1-v4/}.
 *     </li>
 * <li>{@code hint-strategy3-v4 ROOT CONVERSION_DUMP}: the models {@code strategy2-v4} and {@code strategy3-v4}, each
 *     run without hints and with the words of the hard-word table that occur in the correct texts, as
 *     {@code hint-v4} runs {@code strategy1-v4}. The results are in {@code ROOT/evaluation/strategy3-v4/}.</li>
 * </ul>
 */
public final class HintCompatibility {

    /** The logger of the runs. */
    private static final Logger LOG = Logger.getLogger(HintCompatibility.class.getName());

    /** The number of {@code conversion-dump} processes: one, so that the cores are left to the other work. */
    static final int PROCESSES = 1;

    /**
     * The number of examples of changed rows that are written for a pair of variants and a benchmark.
     * Chosen by hand; no measurement is recorded.
     */
    static final int EXAMPLES = 10;

    /** The name of the variant of the engine of version 2, whose files are those of step 10. */
    static final String ENGINE2 = "strategy2-v2";

    /** The header of the table of changed rows. */
    static final String CHANGED_HEADER = "benchmark\tfrom\tto\trows\tchanged_rows\tchanged_percent"
            + "\tstrict_correct_from\tstrict_correct_to\tloose_correct_from\tloose_correct_to";

    /** No instance is made; every method is static. */
    private HintCompatibility() {
    }

    /**
     * Compares the outputs of two variants row by row. A row that converts to the same text in both is not scored
     * again: it is right or wrong in both alike.
     *
     * @param benchmark the name of the benchmark
     * @param from      the name of the first variant
     * @param to        the name of the second variant
     * @param selected  the {@code source TAB target} rows that were converted ({@code selected.tsv} of a run)
     * @param hypFrom   the {@code source TAB output} rows of the first variant (the {@code hypotheses.tsv} of the run)
     * @param hypTo     the same for the second variant
     * @return the counts and the examples
     * @throws IOException if a file cannot be read, or the files do not belong together
     */
    public static Changed compare(String benchmark, String from, String to, Path selected, Path hypFrom, Path hypTo)
            throws IOException {
        List<String[]> reference = new ArrayList<>();
        List<Boolean> scored = new ArrayList<>(); // for every row with a tab, whether it is in reference
        for (String raw : PyText.readLines(selected)) {
            String line = PyText.rstripNewline(raw);
            int tab = line.indexOf('\t');
            if (tab >= 0) {
                String source = line.substring(0, tab);
                String target = line.substring(tab + 1);
                // The rows that score-conversions leaves out for every system
                boolean kept = !EngineRequestsOp.reading(source).strip().isEmpty() && !target.strip().isEmpty();
                scored.add(kept);
                if (kept) {
                    reference.add(new String[] {source, target});
                }
            }
        }
        List<String> first = scoredOutputs(outputs(hypFrom), scored);
        List<String> second = scoredOutputs(outputs(hypTo), scored);
        if (first.size() != reference.size() || second.size() != reference.size()) {
            throw new IOException("the rows do not match: " + reference.size() + " scored rows, " + first.size()
                    + " outputs of " + from + ", " + second.size() + " of " + to);
        }
        int changed = 0;
        int strictFrom = 0;
        int strictTo = 0;
        int looseFrom = 0;
        int looseTo = 0;
        List<Integer> rows = new ArrayList<>();
        for (int i = 0; i < reference.size(); i++) {
            if (first.get(i).equals(second.get(i))) {
                continue;
            }
            changed++;
            rows.add(i);
            String target = reference.get(i)[1].replace("|", "");
            String a = first.get(i).replace("|", "");
            String b = second.get(i).replace("|", "");
            strictFrom += ReadingBands.places(target, a) == 0 ? 1 : 0;
            strictTo += ReadingBands.places(target, b) == 0 ? 1 : 0;
            looseFrom += LooseScoring.places(target, a) == 0 ? 1 : 0;
            looseTo += LooseScoring.places(target, b) == 0 ? 1 : 0;
        }
        List<String> examples = new ArrayList<>();
        int step = Math.max(1, rows.size() / EXAMPLES);
        for (int k = 0; k < rows.size() && examples.size() < EXAMPLES; k += step) {
            int i = rows.get(k);
            examples.add(String.join("\t", benchmark, from, to, EngineRequestsOp.reading(reference.get(i)[0]),
                    reference.get(i)[1], first.get(i), second.get(i)));
        }
        return new Changed(benchmark, from, to, reference.size(), changed, strictFrom, strictTo, looseFrom, looseTo,
                examples);
    }

    /**
     * Returns the hypotheses file of a variant: that of an earlier run or that of a run of this class.
     *
     * @param outDir        the directory of the runs of this class
     * @param earlierDir    the directory of the earlier run
     * @param earlierSystem the variant whose file is in {@code earlierDir}
     * @param system        the variant whose file is asked for
     * @param benchmark     the benchmark name
     * @return {@code SYSTEM__BENCHMARK.full.hypotheses.tsv} in one of the two directories; it may not exist
     */
    private static Path hypotheses(Path outDir, Path earlierDir, String earlierSystem, String system,
            String benchmark) {
        Path dir = system.equals(earlierSystem) ? earlierDir : outDir;
        return dir.resolve(system + "__" + benchmark + ".full.hypotheses.tsv");
    }

    /**
     * Converts and scores the variants on the benchmarks, one after the other, and writes the metrics table: the
     * tables of {@code earlier} (a benchmark's rows of runs that were made before) come first for each benchmark,
     * then the variants in the given order.
     *
     * @param outDir         the directory of the files of the runs; it is created when absent
     * @param conversionDump the {@code conversion-dump} program of the engine
     * @param benchmarks     the benchmark test files of context data by name, {@code test-A} and {@code test-B}
     * @param variants       the runs, in the order they are made
     * @param earlier        the metrics tables of earlier runs by benchmark name, may be empty
     * @param table          the combined metrics table to write
     * @throws IOException          if a file cannot be read or written, or a conversion fails
     * @throws InterruptedException if the wait for the engine is interrupted
     */
    public static void measure(Path outDir, Path conversionDump, Map<String, Path> benchmarks,
            List<Variant> variants, Map<String, List<Path>> earlier, Path table)
            throws IOException, InterruptedException {
        Map<String, List<Path>> byBenchmark = new LinkedHashMap<>();
        for (Variant variant : variants) {
            EngineEvaluation evaluation = new EngineEvaluation(outDir, conversionDump, PROCESSES);
            evaluation.setHintTable(variant.hintTable());
            evaluation.setMostHints(variant.mostHints());
            for (Map.Entry<String, Path> benchmark : benchmarks.entrySet()) {
                LOG.info("variant " + variant.system() + " on " + benchmark.getKey());
                Path metrics = evaluation.evaluateEngine(variant.system(), variant.weights(), variant.tokenizer(),
                        benchmark.getKey(), benchmark.getValue(), 0, -1);
                byBenchmark.computeIfAbsent(benchmark.getKey(), k -> new ArrayList<>()).add(metrics);
            }
        }
        List<Path> tables = new ArrayList<>();
        for (String benchmark : benchmarks.keySet()) {
            tables.addAll(earlier.getOrDefault(benchmark, List.of()));
            tables.addAll(byBenchmark.getOrDefault(benchmark, List.of()));
        }
        EngineEvaluation.combine(tables, table);
    }

    /**
     * Reads the output column of a hypotheses file of {@code source TAB output} rows.
     *
     * @param file the hypotheses file
     * @return the outputs in the order of the rows
     * @throws IOException if the file cannot be read or a row does not have 2 columns
     */
    private static List<String> outputs(Path file) throws IOException {
        List<String> outputs = new ArrayList<>();
        for (String raw : PyText.readLines(file)) {
            String[] cols = PyText.split(PyText.rstripNewline(raw), '\t');
            if (cols.length != 2) {
                throw new IOException(file + ": expected 2 columns, got " + cols.length + " in " + raw);
            }
            outputs.add(cols[1]);
        }
        return outputs;
    }

    /**
     * Runs a command of this class.
     *
     * @param args the command and its arguments, {@code hint-compat|hint-most|hint-v4 ROOT CONVERSION_DUMP}
     * @param out  where the results are printed
     * @return 0 on success, 2 on wrong arguments
     * @throws IOException          if a file cannot be read or written, or a conversion fails
     * @throws InterruptedException if the wait for the engine is interrupted
     */
    public static int run(String[] args, PrintStream out) throws IOException, InterruptedException {
        if (args.length != 3) {
            out.println("usage: hint-compat|hint-most|hint-v4|hint-strategy3-v4 ROOT CONVERSION_DUMP");
            return 2;
        }
        Strategy2DataLayout layout = new Strategy2DataLayout(Path.of(args[1]));
        Path conversionDump = Path.of(args[2]);
        Path evaluation = layout.evaluationDir();
        Path outDir = evaluation.resolve("hint-compat");
        Map<String, Path> benchmarks = new LinkedHashMap<>();
        benchmarks.put("test-A", layout.contextTestA());
        benchmarks.put("test-B", layout.contextTestB());
        Path hardWords = layout.hardWords();
        List<Variant> variants = new ArrayList<>();
        Map<String, List<Path>> earlier = new LinkedHashMap<>();
        List<String[]> pairs = new ArrayList<>(); // from, to
        Path table;
        Path engine2 = evaluation.resolve("strategy2");
        String stem;
        // The directory and the name of the earlier run that the first variant of a pair may be
        String earlierSystem = ENGINE2;
        if (args[0].equals("hint-compat")) {
            Path model = evaluation.getParent().resolve("models/strategy2-v2");
            Path weights = model.resolve("strategy2-v2.bin");
            Path tokenizer = model.resolve("tokenizer.json");
            variants.add(new Variant("strategy2-v2@engine4-hints", weights, tokenizer, hardWords, 0));
            variants.add(new Variant("strategy2-v2@engine4-nohints", weights, tokenizer, null, 0));
            for (String benchmark : benchmarks.keySet()) {
                // The earlier run of the engine of version 2 has the rows of the system strategy2-v2 only
                earlier.put(benchmark, List.of(engine2.resolve("strategy2-v2__" + benchmark + ".full.metrics.tsv")));
            }
            pairs.add(new String[] {ENGINE2, "strategy2-v2@engine4-nohints"});
            pairs.add(new String[] {"strategy2-v2@engine4-nohints", "strategy2-v2@engine4-hints"});
            table = outDir.resolve("metrics-hint-compat.tsv");
            stem = "changed-hint-compat";
        } else if (args[0].equals("hint-most")) {
            Path model = evaluation.getParent().resolve("models/strategy2-v4");
            Path weights = model.resolve("strategy2-v4.bin");
            Path tokenizer = model.resolve("tokenizer.json");
            variants.add(new Variant("strategy2-v4@nohints", weights, tokenizer, null, 0));
            variants.add(new Variant("strategy2-v4@most4", weights, tokenizer, hardWords, 4));
            variants.add(new Variant("strategy2-v4@most10", weights, tokenizer, hardWords, 10));
            pairs.add(new String[] {"strategy2-v4@nohints", "strategy2-v4@most4"});
            pairs.add(new String[] {"strategy2-v4@most4", "strategy2-v4@most10"});
            table = outDir.resolve("metrics-hint-most.tsv");
            stem = "changed-hint-most";
        } else if (args[0].equals("hint-v4")) {
            outDir = evaluation.resolve("strategy1-v4");
            engine2 = evaluation.resolve("full");
            earlierSystem = "strategy1-v2";
            Files.createDirectories(outDir);
            Path answerWords = outDir.resolve("hard_words-answers.tsv");
            int words = AnswerHintTable.write(hardWords, List.copyOf(benchmarks.values()), answerWords);
            out.println("hint words that occur in the correct texts: " + words);
            Path model = evaluation.getParent().resolve("models/strategy1-v4");
            Path weights = model.resolve("strategy1-v4.bin");
            Path tokenizer = model.resolve("tokenizer.json");
            variants.add(new Variant("strategy1-v4@nohints", weights, tokenizer, null, 0));
            variants.add(new Variant("strategy1-v4@answerhints", weights, tokenizer, answerWords, 0));
            for (String benchmark : benchmarks.keySet()) {
                earlier.put(benchmark,
                        List.of(engine2.resolve("final/strategy1-v2__" + benchmark + ".metrics.tsv")));
            }
            pairs.add(new String[] {earlierSystem, "strategy1-v4@nohints"});
            pairs.add(new String[] {"strategy1-v4@nohints", "strategy1-v4@answerhints"});
            table = outDir.resolve("metrics-strategy1-v4.tsv");
            stem = "changed-strategy1-v4";
        } else if (args[0].equals("hint-strategy3-v4")) {
            outDir = evaluation.resolve("strategy3-v4");
            Files.createDirectories(outDir);
            Path answerWords = outDir.resolve("hard_words-answers.tsv");
            int words = AnswerHintTable.write(hardWords, List.copyOf(benchmarks.values()), answerWords);
            out.println("hint words that occur in the correct texts: " + words);
            for (String run : List.of("strategy2-v4", "strategy3-v4")) {
                Path model = evaluation.getParent().resolve("models").resolve(run);
                Path weights = model.resolve(run + ".bin");
                Path tokenizer = model.resolve("tokenizer.json");
                variants.add(new Variant(run + "@nohints", weights, tokenizer, null, 0));
                variants.add(new Variant(run + "@answerhints", weights, tokenizer, answerWords, 0));
                pairs.add(new String[] {run + "@nohints", run + "@answerhints"});
            }
            table = outDir.resolve("metrics-strategy3-v4.tsv");
            stem = "changed-strategy3-v4";
        } else {
            out.println("unknown command " + args[0]);
            return 2;
        }
        measure(outDir, conversionDump, benchmarks, variants, earlier, table);
        out.println("metrics table: " + table);
        List<Changed> changes = new ArrayList<>();
        for (String benchmark : benchmarks.keySet()) {
            for (String[] pair : pairs) {
                Path selected = outDir.resolve(variants.get(0).system() + "__" + benchmark + ".full.selected.tsv");
                changes.add(compare(benchmark, pair[0], pair[1], selected,
                        hypotheses(outDir, engine2, earlierSystem, pair[0], benchmark),
                        hypotheses(outDir, engine2, earlierSystem, pair[1], benchmark)));
            }
        }
        writeChanges(changes, outDir.resolve(stem + ".tsv"), outDir.resolve(stem + "-examples.tsv"));
        for (Changed change : changes) {
            out.println(change.line());
        }
        return 0;
    }

    /**
     * Returns the outputs of the scored rows. A hypotheses file of an earlier run may hold the rows that are not scored
     * too (an empty reading or correct text); then those are dropped.
     *
     * @param outputs the outputs of a hypotheses file
     * @param scored  whether each row of the benchmark is scored
     * @return the outputs of the scored rows if {@code outputs} has one for every row of the benchmark, and otherwise
     *         {@code outputs} unchanged
     */
    private static List<String> scoredOutputs(List<String> outputs, List<Boolean> scored) {
        if (outputs.size() != scored.size()) {
            return outputs;
        }
        List<String> kept = new ArrayList<>();
        for (int i = 0; i < scored.size(); i++) {
            if (scored.get(i)) {
                kept.add(outputs.get(i));
            }
        }
        return kept;
    }

    /**
     * Writes the table of changed rows and the file of examples.
     *
     * @param changes  the comparisons
     * @param table    the table of the counts
     * @param examples the examples, {@code benchmark TAB from TAB to TAB reading TAB correct TAB output of from TAB
     *                 output of to}
     * @throws IOException if a file cannot be written
     */
    public static void writeChanges(List<Changed> changes, Path table, Path examples) throws IOException {
        StringBuilder counts = new StringBuilder(CHANGED_HEADER).append('\n');
        StringBuilder rows = new StringBuilder("benchmark\tfrom\tto\treading\tcorrect\toutput_from\toutput_to\n");
        for (Changed change : changes) {
            counts.append(change.line()).append('\n');
            for (String example : change.examples()) {
                rows.append(example).append('\n');
            }
        }
        Files.writeString(table, counts, StandardCharsets.UTF_8);
        Files.writeString(examples, rows, StandardCharsets.UTF_8);
    }

    /**
     * One run of the engine.
     *
     * @param system    the name of the variant, which is the {@code system} column of the metrics table
     * @param weights   the weight file of the model
     * @param tokenizer the {@code tokenizer.json} of the model
     * @param hintTable the table of hint words, or {@code null} to give no hints
     * @param mostHints the most hints of a reading, 0 for the engine's own number
     */
    public record Variant(String system, Path weights, Path tokenizer, Path hintTable, int mostHints) {}

    /**
     * The rows that two variants convert differently.
     *
     * @param benchmark   {@code test-A} or {@code test-B}
     * @param from        the name of the first variant
     * @param to          the name of the second variant
     * @param rows        the number of scored rows
     * @param changed     the number of rows whose outputs differ (the bunsetsu marks included)
     * @param strictFrom  the changed rows that the first variant converts exactly right
     * @param strictTo    the changed rows that the second variant converts exactly right
     * @param looseFrom   the changed rows that the first variant converts right except for notation
     * @param looseTo     the changed rows that the second variant converts right except for notation
     * @param examples    some changed rows: reading, correct text, output of the first, output of the second
     */
    public record Changed(String benchmark, String from, String to, int rows, int changed, int strictFrom,
            int strictTo, int looseFrom, int looseTo, List<String> examples) {

        /**
         * Returns the line of the table of changed rows.
         *
         * @return the columns of {@link HintCompatibility#CHANGED_HEADER} separated by tabs, without the line end; the
         *         share of changed rows is 0 when there is no scored row
         */
        String line() {
            return String.join("\t", benchmark, from, to, Integer.toString(rows), Integer.toString(changed),
                    ReadingBands.fixed(rows == 0 ? 0 : 100.0 * changed / rows, 2), Integer.toString(strictFrom),
                    Integer.toString(strictTo), Integer.toString(looseFrom), Integer.toString(looseTo));
        }
    }
}
