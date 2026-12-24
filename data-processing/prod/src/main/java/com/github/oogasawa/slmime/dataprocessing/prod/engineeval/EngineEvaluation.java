package com.github.oogasawa.slmime.dataprocessing.prod.engineeval;

import com.github.oogasawa.slmime.dataprocessing.prod.CompareSystemsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.EngineRequestsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.Operation;
import com.github.oogasawa.slmime.dataprocessing.prod.ScoreConversionsOp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Measures the conversion accuracy of the C++ engine ({@code conversion-dump}), Mozc and Anthy on a benchmark
 * test file of context data, and writes one metrics table per system and benchmark (see
 * {@link ScoreConversionsOp}). All files of a run are put in one directory and are named
 * {@code SYSTEM__BENCHMARK.SCOPE.KIND}, where the scope is {@code full} for all rows and {@code sampleN} for the
 * {@code N} rows that {@code eval/greedy_check.py} would choose.
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.prod.EvaluateEngineOp} uses it.
 * It starts {@code conversion-dump} processes and writes files in the output
 * directory, and it keeps the settings of the setters, so one thread must use one object at a time. For example,
 * {@code evaluateEngine("strategy1-v2", ..., "test-A", ..., 1000, -1)} writes
 * {@code strategy1-v2__test-A.sample1000.metrics.tsv} and the files it is made from.
 */
public final class EngineEvaluation {
    /** Logger of this class; it receives the number of rows converted. */
    private static final Logger LOG = Logger.getLogger(EngineEvaluation.class.getName());

    /** The directory that receives every file of a run. */
    private final Path outDir;
    /** The {@code conversion-dump} program of the engine. */
    private final Path conversionDump;
    /** The number of {@code conversion-dump} processes that run at the same time. */
    private final int shards;
    /** The rows per band of reading length, or 0 to choose by a row count. */
    private int perBand;
    /** The table of hint words, or null for none. */
    private Path hintTable;
    /** The most hints of a reading, or 0 for the engine's own number. */
    private int mostHints;

    /**
     * Creates an evaluation.
     *
     * @param outDir         the directory that receives every file; it is created when absent
     * @param conversionDump the {@code conversion-dump} program of the engine
     * @param shards         the number of {@code conversion-dump} processes that run at the same time
     * @throws IOException if the directory cannot be created
     */
    public EngineEvaluation(Path outDir, Path conversionDump, int shards) throws IOException {
        this.outDir = Files.createDirectories(outDir);
        this.conversionDump = conversionDump;
        this.shards = shards;
    }

    /**
     * Writes the tables one under the other with the header once.
     *
     * @param tables the metrics tables
     * @param out    the combined table
     * @throws IOException if a table cannot be read or the result cannot be written
     */
    public static void combine(List<Path> tables, Path out) throws IOException {
        StringBuilder sb = new StringBuilder(ScoreConversionsOp.HEADER).append('\n');
        for (Path table : tables) {
            List<String> lines = Files.readAllLines(table, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.get(0).equals(ScoreConversionsOp.HEADER)) {
                throw new IOException("not a metrics table: " + table);
            }
            for (String line : lines.subList(1, lines.size())) {
                sb.append(line).append('\n');
            }
        }
        Files.writeString(out, sb, StandardCharsets.UTF_8);
    }

    /**
     * Joins arrays of strings into one.
     *
     * @param parts the arrays, in order
     * @return a new array with all their elements
     */
    private static String[] concat(String[]... parts) {
        List<String> all = new ArrayList<>();
        for (String[] part : parts) {
            all.addAll(List.of(part));
        }
        return all.toArray(new String[0]);
    }

    /**
     * Sends the requests to {@link #shards} processes of {@code conversion-dump} and joins the answers in order.
     *
     * <p>The lines of the requests file are divided into runs of equal length, one for each process, and written to
     * {@code ANSWERS.shard-N.in}; each process writes {@code .out} and {@code .err} files next to it. The processes
     * run at the same time; the cost is that of the conversion. The processes are stopped if one fails.
     *
     * @param weights the weight file
     * @param tokenizer the {@code tokenizer.json} of the model
     * @param requests the file of requests, one for each line
     * @param answers the file that receives the answers, one for each request, in the order of the requests
     * @throws IOException if a file cannot be read or written, a process ends with a status other than 0, or the
     *     number of answers differs from the number of requests
     * @throws InterruptedException if the wait for a process is interrupted
     */
    void converse(Path weights, Path tokenizer, Path requests, Path answers)
            throws IOException, InterruptedException {
        List<String> lines = Files.readAllLines(requests, StandardCharsets.UTF_8);
        int size = (lines.size() + shards - 1) / shards;
        List<Process> processes = new ArrayList<>();
        List<Path> outputs = new ArrayList<>();
        try {
            for (int i = 0; i < shards && i * size < lines.size(); i++) {
                Path in = Path.of(answers + ".shard-" + i + ".in");
                Path out = Path.of(answers + ".shard-" + i + ".out");
                Files.write(in, lines.subList(i * size, Math.min(lines.size(), (i + 1) * size)),
                        StandardCharsets.UTF_8);
                ProcessBuilder builder = new ProcessBuilder(dumpCommand(conversionDump, weights, tokenizer, hintTable))
                        .redirectInput(in.toFile()).redirectOutput(out.toFile())
                        .redirectError(Path.of(answers + ".shard-" + i + ".err").toFile());
                if (mostHints > 0) {
                    builder.environment().put("SLM_IME_MOST_HINTS", Integer.toString(mostHints));
                }
                processes.add(builder.start());
                outputs.add(out);
            }
            for (Process process : processes) {
                int status = process.waitFor();
                if (status != 0) {
                    throw new IOException("conversion-dump ended with status " + status + "; see " + answers
                            + ".shard-*.err");
                }
            }
        } finally {
            for (Process process : processes) {
                process.destroy();   // a no-op for the ones that have ended
            }
        }
        List<String> all = new ArrayList<>();
        for (Path out : outputs) {
            all.addAll(Files.readAllLines(out, StandardCharsets.UTF_8));
        }
        if (all.size() != lines.size()) {
            throw new IOException("sent " + lines.size() + " requests, got " + all.size() + " answers");
        }
        Files.write(answers, all, StandardCharsets.UTF_8);
        LOG.info("converted " + all.size() + " rows with " + processes.size() + " processes");
    }

    /**
     * Returns the command line of one {@code conversion-dump} process. The table of hints is the third argument
     * only when there is one.
     *
     * @param conversionDump the {@code conversion-dump} program
     * @param weights        the weight file
     * @param tokenizer      the {@code tokenizer.json} of the model
     * @param hintTable      the table of hint words, or {@code null} for none
     * @return the command, run at the lowest priority with {@code nice}
     */
    public static List<String> dumpCommand(Path conversionDump, Path weights, Path tokenizer, Path hintTable) {
        List<String> command = new ArrayList<>(List.of("nice", "-n", "19", conversionDump.toString(),
                weights.toString(), tokenizer.toString()));
        if (hintTable != null) {
            command.add(hintTable.toString());
        }
        return command;
    }

    /**
     * Converts the chosen rows with the engine and scores the output.
     *
     * @param system       the name of the model, such as {@code strategy1-v2}
     * @param weights      the weight file
     * @param tokenizer    the {@code tokenizer.json} of the model
     * @param benchmark    the name of the benchmark, {@code test-A} or {@code test-B}
     * @param source       the benchmark test file of context data
     * @param count        the number of rows, 0 for all rows (see {@link EngineRequestsOp})
     * @param maxSourceLen the longest source in code points that {@code greedy_check.py} converts, or -1 for no limit
     * @return the metrics table
     * @throws IOException          if a file cannot be read or written, or a process fails
     * @throws InterruptedException if the wait for a process is interrupted
     */
    public Path evaluateEngine(String system, Path weights, Path tokenizer, String benchmark, Path source, int count,
            long maxSourceLen) throws IOException, InterruptedException {
        Path requests = file(system, benchmark, count, "requests.jsonl");
        Path selected = file(system, benchmark, count, "selected.tsv");
        Path answers = file(system, benchmark, count, "answers.jsonl");
        Path metrics = file(system, benchmark, count, "metrics.tsv");
        run(new EngineRequestsOp(), concat(new String[] {source.toString(), requests.toString(), selected.toString()},
                selection(count), new String[] {"--max-source-len", Long.toString(maxSourceLen)}));
        converse(weights, tokenizer, requests, answers);
        run(new ScoreConversionsOp(), "--system", system, "--benchmark", benchmark, "--reference",
                selected.toString(), "--answers", answers.toString(), "--output", metrics.toString(),
                "--hypotheses-out", file(system, benchmark, count, "hypotheses.tsv").toString());
        return metrics;
    }

    /**
     * Converts the chosen rows with Mozc or Anthy (without context) and scores the output. The boundary column is
     * left empty because they write no bunsetsu marks.
     *
     * @param system       {@code mozc} or {@code anthy}
     * @param benchmark    the name of the benchmark
     * @param source       the benchmark test file of context data
     * @param count        the number of rows, 0 for all rows
     * @param maxSourceLen the longest source in code points, or -1 for no limit
     * @return the metrics table
     * @throws IOException if a file cannot be read or written, or the conversion fails
     */
    public Path evaluateExternal(String system, String benchmark, Path source, int count, long maxSourceLen)
            throws IOException {
        Path requests = file(system, benchmark, count, "requests.jsonl");
        Path selected = file(system, benchmark, count, "selected.tsv");
        Path plain = file(system, benchmark, count, "plain.tsv");
        Path hypotheses = file(system, benchmark, count, "hypotheses.tsv");
        Path metrics = file(system, benchmark, count, "metrics.tsv");
        Path times = file(system, benchmark, count, "times.txt");
        run(new EngineRequestsOp(), concat(new String[] {source.toString(), requests.toString(), selected.toString()},
                selection(count), new String[] {"--max-source-len", Long.toString(maxSourceLen), "--plain-out",
                    plain.toString()}));
        Files.deleteIfExists(requests);
        run(new CompareSystemsOp(), system, plain.toString(), "--output", hypotheses.toString(),
                "--ms-out", times.toString());
        run(new ScoreConversionsOp(), "--system", system, "--benchmark", benchmark, "--reference",
                plain.toString(), "--hypotheses", hypotheses.toString(), "--output", metrics.toString(),
                "--no-boundary", "--times", times.toString());
        return metrics;
    }

    /**
     * Returns the path of a file of a run in the output directory.
     *
     * @param system the name of the system
     * @param benchmark the name of the benchmark
     * @param count the row count of the run
     * @param kind the kind of the file, such as {@code metrics.tsv}
     * @return {@code outDir/SYSTEM__BENCHMARK.SCOPE.KIND}
     */
    private Path file(String system, String benchmark, int count, String kind) {
        return outDir.resolve(system + "__" + benchmark + "." + scopeName(count) + "." + kind);
    }

    /**
     * Runs an operation of this module and turns its failure into an exception.
     *
     * @param operation the operation
     * @param args the arguments of the operation
     * @throws IOException if the operation ends with a status other than 0 or throws
     */
    private static void run(Operation operation, String... args) throws IOException {
        try {
            int status = operation.run(args);
            if (status != 0) {
                throw new IOException(operation.name() + " ended with status " + status);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(operation.name() + " failed: " + e.getMessage(), e);
        }
    }

    /**
     * Returns the scope name of a row count.
     *
     * @param count the number of rows, 0 for all rows
     * @return {@code full} for 0, else {@code sampleN}
     */
    static String scope(int count) {
        return count == 0 ? "full" : "sample" + count;
    }

    /**
     * Returns the scope name used in the file names of this evaluation.
     *
     * @param count the number of rows, 0 for all rows
     * @return {@code bandN} when the rows are chosen per band, else {@link #scope(int)}
     */
    private String scopeName(int count) {
        return perBand > 0 ? "band" + perBand : scope(count);
    }

    /**
     * Returns the arguments of {@link EngineRequestsOp} that choose the rows.
     *
     * @param count the number of rows, ignored when the rows are chosen per band
     * @return {@code --per-band N} or {@code --count N}
     */
    private String[] selection(int count) {
        return perBand > 0 ? new String[] {"--per-band", Integer.toString(perBand)}
                : new String[] {"--count", Integer.toString(count)};
    }

    /**
     * Gives the model hints from a table of words (the third argument of {@code conversion-dump}) in every
     * conversion that this evaluation makes from now on. Without it the engine converts without hints.
     *
     * @param table the table of the words, {@code reading TAB word} lines; {@code null} for no hints
     */
    public void setHintTable(Path table) {
        this.hintTable = table;
    }

    /**
     * Sets how many words of the table the engine gives the model at most, by the environment variable
     * {@code SLM_IME_MOST_HINTS} of {@code conversion-dump}. The engine's own number (4) is used when it is not set.
     *
     * @param most the most hints of a reading, 0 for the engine's own number
     */
    public void setMostHints(int most) {
        this.mostHints = most;
    }

    /**
     * Chooses the rows per band of reading length instead of by a row count: up to {@code perBand} rows from each
     * band (see {@link EngineRequestsOp}). The {@code count} arguments of the evaluate methods are ignored then and
     * the scope of the file names is {@code bandN}.
     *
     * @param perBand the rows per band, 0 for the choice by row count
     */
    public void setPerBand(int perBand) {
        this.perBand = perBand;
    }
}
