package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.data.AccuracyTable;
import com.github.oogasawa.slmime.dataprocessing.plan.data.BunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import com.github.oogasawa.slmime.dataprocessing.plan.data.ChunksByPurpose;
import com.github.oogasawa.slmime.dataprocessing.plan.data.DictFixedBunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.PairIntermediateChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.ReadingDictionaries;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitContextDataAB;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitDictFixedBunsetsuAB;
import com.github.oogasawa.slmime.dataprocessing.plan.data.WeightFile;
import com.github.oogasawa.slmime.dataprocessing.plan.ops.BunsetsuRows;
import com.github.oogasawa.slmime.dataprocessing.plan.ops.HintRows;
import com.github.oogasawa.slmime.dataprocessing.plan.train.B200TrainingJob;
import com.github.oogasawa.slmime.dataprocessing.plan.train.TrainingSettings;
import com.github.oogasawa.slmime.dataprocessing.plan.train.WeightExporter;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.ScoreConversionsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.SampleByLengthOp;
import com.github.oogasawa.slmime.dataprocessing.prod.SelectPagesOp;
import com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata.ContextDataBuilder;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.SudachiSegmenter;
import com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Py;
import com.github.oogasawa.slmime.dataprocessing.prod.engineeval.EngineEvaluation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Strategy 2: the procedure that makes the best model, from the whole Japanese Wikipedia and a sample of FineWeb-2.
 *
 * <p>The methods are the steps of the document on the work procedure of strategy 2
 * ({@code Strategy2Overview_261219_oo01}), with its numbers. Step 1 of the document, downloading FineWeb-2, has no method: {@link #step2(Path)} reads only the parquet
 * row groups it needs from Hugging Face, at the fixed revision {@value #FINEWEB2_REVISION}, with HTTP range requests.
 * The document has no step 3. Step 9 exports the weights and step 10 measures strategy2-v2, with a comparison with Zenzai v3.2-small.</p>
 *
 * <p>The readings that Qwen3.8 wrote (step 4) are not made again: step 4 takes them from where
 * {@link Strategy2DataLayout} places them. Step 5 fixes only the chunks whose dictionary-fixed bunsetsu data is not
 * there yet.</p>
 *
 * <p>All data is placed by {@link Strategy2DataLayout}; this class asks it and nothing else.</p>
 *
 * <p>The first model of strategy 2 is version 2: it learns the context data, without dictionary hints.</p>
 *
 * <h2>Step 10: comparison with Zenzai v3.2-small</h2>
 *
 * <p>Step 10, comparison with Zenzai v3.2-small (the plan of step 10 of strategy 2,
 * Strategy2ZenzaiComparisonPlan_261221_oo01). This code is the one source of truth of how Zenzai is built, run
 * and scored; the manual recipe of the earlier experiment (zenzai_RECIPE.txt on 5.13) is only its reference.</p>
 *
 * <p>Purpose: show how far strategy2-v2 is above Zenzai v3.2-small on the same rows and with the same scoring
 * program as Mozc, Anthy and strategy2-v2. The earlier experiment (u123456e8, about 45M training rows, 2,500
 * FineWeb-2 sentences) found strategy 2's model slightly above Zenzai v3.2-small.</p>
 *
 * <p>Not measured: the time per row of Zenzai (it runs on a different machine from the other systems, so the times
 * cannot be compared; ms_per_row is left empty).</p>
 *
 * <p>Step 10 also measures "zenz v3.2-small alone" (section G of the plan). Zenzai only returns strings that are
 * made of dictionary words and match the typed reading. Zenz alone has no dictionary: the model writes the
 * characters freely, which is the same form as the model of SLM-IME. Measured on the same rows with the same
 * scoring, it shows (1) the difference between the two models (strategy2-v2 and zenz alone) and (2) the effect
 * of tying the answer to a dictionary (zenz alone and Zenzai), which indicates how far SLM-IME could rise with a
 * check of the reading.</p>
 */
public final class Strategy2 {

    /**
     * The seed of {@code sample-by-length} that made test-B, which is also the default of {@code sample-by-length}.
     * Chosen by hand; no measurement is recorded.
     */
    public static final long TEST_B_SEED = 20261216L;

    /**
     * The fewest rows test-B may have: {@code sample-by-length} writes nothing when the bands can give fewer in all.
     * Chosen by hand; no measurement is recorded.
     */
    public static final long TEST_B_MIN_ROWS = 10_000L;

    /** The revision of FineWeb-2 on Hugging Face that every sample was taken from; it has been {@code main} since 2025-10-27. */
    public static final String FINEWEB2_REVISION = "af9c13333eb981300149d5ca60a8e9d659b276b9";

    /** The number of threads of {@code clean-readings}, few enough not to take all the cores of the computer. */
    public static final int CLEAN_READINGS_WORKERS = 8;

    /**
     * The number of {@code conversion-dump} processes of step 10. It is 1, as Mozc and Anthy convert the sentences
     * one after another in one process, so that the times of the three systems are measured in the same way.
     */
    public static final int EVALUATION_PROCESSES = 1;

    /** The name of the model of version 2 of strategy 2, without dictionary hints. */
    public static final String RUN_NAME = "strategy2-v2";

    /**
     * The training job of {@link #RUN_NAME}: 4 GPUs. The memory is not measured for 4 GPUs: the earlier job of
     * {@code u1to10} (89,614,919 rows, 2 GPUs) had a MaxRSS of about 800 GiB, and each GPU process reads all rows.
     * It is the most that b200-04 gives one job: the cluster allows 8000M per CPU (MaxMemPerCPU) and the node has
     * 224 CPUs, so 1750G takes the whole node.
     */
    public static final B200TrainingJob TRAINING_JOB =
            new B200TrainingJob(RUN_NAME, 4, "1750G", "3-00:00:00", TrainingSettings.SHARED);

    /** The name of the model of version 4 of strategy 2, trained with dictionary hints. */
    public static final String HINT_RUN_NAME = "strategy2-v4";

    /** The training job of {@link #HINT_RUN_NAME}: the settings of {@link #TRAINING_JOB}, the hint data. */
    public static final B200TrainingJob HINT_TRAINING_JOB =
            new B200TrainingJob(HINT_RUN_NAME, 4, "1750G", "3-00:00:00", TrainingSettings.SHARED);

    /**
     * The shortest reading of a hint, in kana: the limit of {@code DictionaryHints} of the engine of version 4 when the
     * hint data was made. The engine uses 5 since commit 953e832 of 2026-12-22.
     */
    public static final int HINT_SHORTEST = 6;

    /** The fewest characters of a hinted word: the limit of the engine of version 4. */
    public static final int HINT_FEWEST_CHARS = 3;

    /**
     * The most hints from the dictionary in a row: the limit of the engine of version 4 when the hint data was made.
     * The engine uses 10 since commit 51961b3 of 2026-12-22.
     */
    public static final int HINT_MOST = 4;

    /** The longest source, in characters; the same as the {@code max-len} of {@link TrainingSettings#SHARED}. */
    public static final int HINT_MAX_LEN = 192;

    /** The number of threads that make hints, few enough for a job of 32 CPUs. */
    public static final int HINT_WORKERS = 24;

    /**
     * The samples of FineWeb-2 that strategy 2 learns, in the order they were taken (125,831 chunks).
     *
     * <p>fw1 is checked: the first parquet file gives the same 39 chunks as the fw1 of 2026-10-28, byte for byte.
     * The arguments of fw2 and fw3 are those of the earlier record and are not checked yet. u7 to u10 are those of
     * {@code fw7_10_meta/run.sh} on at022vm02, and fw4 has the same arguments as u7.</p>
     */
    public static final List<Sample> SAMPLES = List.of(
            new Sample("fw1", 1, 0, 4, 3_300_000L),
            new Sample("fw2", 2, 10_000, 3, 3_300_000L),
            new Sample("fw3", 3, 20_000, 3, 3_300_000L),
            new Sample("fw4", 4, 60_000, 12, 1_000_000_000L),
            new Sample("u7", 5, 80_000, 12, 1_000_000_000L),
            new Sample("u8", 6, 100_000, 12, 1_000_000_000L),
            new Sample("u9", 7, 120_000, 12, 1_000_000_000L),
            new Sample("u10", 8, 140_000, 12, 1_000_000_000L));

    /** The name of a chunk of the hiragana-kanji pair intermediate data. */
    private static final Pattern CHUNK_NAME = Pattern.compile("(wiki|fw)_\\d{7}\\.tsv");

    /** The logger of strategy 2. */
    private static final Logger logger = Logger.getLogger(Strategy2.class.getName());

    /** The repository of AzooKeyKanaKanjiConverter, which contains Zenzai and its command line tool. */
    public static final String ZENZAI_REPOSITORY = "https://github.com/azooKey/AzooKeyKanaKanjiConverter";

    /** The commit of AzooKeyKanaKanjiConverter that is measured (v0.11.1-81). */
    public static final String ZENZAI_COMMIT = "fddde10d346ed13b4ae0058327be38e8b26c8900";

    /** The release of the llama.cpp shared libraries that Zenzai links. */
    public static final String LLAMA_RELEASE = "b4846";

    /** The address of the zip of the llama.cpp shared libraries. */
    public static final String LLAMA_URL = "https://github.com/fkunn1326/llama.cpp/releases/download/"
            + LLAMA_RELEASE + "/llama-" + LLAMA_RELEASE + "-bin-ubuntu-x64.zip";

    /** The sha256 of the zip at {@link #LLAMA_URL}. */
    public static final String LLAMA_SHA256 = "f21735d69f9fcee5e633b5518cd92fe36f508c51d23d8fdfc4b1a85d4b586015";

    /** The file name of the model in the package directory. */
    public static final String ZENZAI_MODEL_FILE = "zenz-v3.2-small-Q5_K_M.gguf";

    /** The address of the model (Hugging Face, fixed revision). */
    public static final String ZENZAI_MODEL_URL =
            "https://huggingface.co/Miwa-Keita/zenz-v3.2-small-gguf/resolve/ef3e66e3665fe6a19598e6578e9b88a994b647fd/"
                    + "ggml-model-Q5_K_M.gguf";

    /** The sha256 of the model file. */
    public static final String ZENZAI_MODEL_SHA256 = "29c223d4c23327b80fd13ebb5ab2555057a46317997d5da391584ffbef0db673";

    /**
     * The inference limit of Zenzai ({@code --config_zenzai_inference_limit}).
     * Chosen by hand; no measurement is recorded.
     */
    public static final int ZENZAI_INFERENCE_LIMIT = 10;

    /**
     * The number of rows in one input file of {@code CliTool evaluate}.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int ZENZAI_FILE_ROWS = 100;

    /**
     * The number of parallel jobs of {@code swift build}.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int ZENZAI_BUILD_JOBS = 8;

    /** The systems of the table with Zenzai, in the order of the table. */
    public static final List<String> ZENZAI_TABLE_SYSTEMS =
            List.of("strategy2-v2", "strategy1-v2", "mozc", "anthy", "zenzai");

    /** The systems of the table with zenz alone, in the order of the table. */
    public static final List<String> ZENZ_TABLE_SYSTEMS =
            List.of("strategy2-v2", "zenzai", "zenz", "strategy1-v2", "mozc", "anthy");

    /** The mark that starts the context in the prompt of zenz v3 (U+EE02). */
    public static final String ZENZ_CONTEXT_MARK = "\uEE02";

    /** The mark that starts the input (the katakana reading) in the prompt of zenz v3 (U+EE00). */
    public static final String ZENZ_INPUT_MARK = "\uEE00";

    /** The mark that starts the output in the prompt of zenz v3 (U+EE01). */
    public static final String ZENZ_OUTPUT_MARK = "\uEE01";

    /**
     * The number of characters at the end of the context that the prompt keeps.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int ZENZ_CONTEXT_CHARS = 40;

    /** The context length of the model (n_ctx_train of the gguf, which is also the {@code -c} of the server). */
    public static final int ZENZ_CONTEXT_LENGTH = 1024;

    /**
     * The threads of one {@code llama-server}.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int ZENZ_THREADS = 4;

    /**
     * The tokens that the answer may have beyond the number of characters of the reading.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int ZENZ_EXTRA_TOKENS = 32;

    /** The characters of the Unicode block hiragana that become katakana: U+3041 to U+3096. */
    private static final int HIRAGANA_FIRST = 0x3041;

    /** The last hiragana letter that becomes katakana. */
    private static final int HIRAGANA_LAST = 0x3096;

    /** The distance between a hiragana letter and its katakana. */
    private static final int KATAKANA_OFFSET = 0x60;

    /** The separator between the context and the reading in a source of the context data (U+001F). */
    private static final char SOURCE_SEPARATOR = '\u001f';

    /** The places of all data of strategy 2. */
    private final Strategy2DataLayout layout;

    /**
     * Creates strategy 2.
     *
     * @param layout the places of all data of strategy 2
     */
    public Strategy2(Strategy2DataLayout layout) {
        this.layout = layout;
    }

    /**
     * Adds a sample to the directory of the excluded samples, once: links to its chunks, and the rows of its
     * {@code provenance.tsv} after the heading line of the first sample.
     *
     * @param exclude the directory of the excluded samples
     * @param sample  the directory of the sample
     * @throws IOException if the links or the table cannot be written
     */
    static void addToExclude(Path exclude, Path sample) throws IOException {
        Path added = exclude.resolve(".added_" + sample.getFileName());
        if (Files.exists(added)) {
            return;
        }
        for (Path chunk : list(sample, CHUNK_NAME)) {
            Path link = exclude.resolve(chunk.getFileName());
            Files.deleteIfExists(link);
            Files.createSymbolicLink(link, chunk.toAbsolutePath());
        }
        Path table = exclude.resolve("provenance.tsv");
        List<String> existing = Files.exists(table) ? Files.readAllLines(table, StandardCharsets.UTF_8) : List.of();
        List<String> lines = Files.readAllLines(sample.resolve("provenance.tsv"), StandardCharsets.UTF_8);
        List<String> rows = lines.isEmpty() ? List.of() : lines.subList(1, lines.size());
        List<String> result = new ArrayList<>(existing);
        if (existing.isEmpty() && !lines.isEmpty()) {
            result.add(lines.get(0));
        }
        // a run that ended after the rows were written and before the mark must not write them again
        if (Collections.indexOfSubList(existing, rows) < 0) {
            result.addAll(rows);
        }
        Path partial = exclude.resolve("provenance.tsv.partial");
        Files.writeString(partial, result.isEmpty() ? "" : String.join("\n", result) + "\n", StandardCharsets.UTF_8);
        Files.move(partial, table, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.createFile(added);
    }

    /**
     * Runs a script file with {@code bash} in a directory and waits for it; the output goes to the log file next to
     * the script.
     *
     * @param work   the directory
     * @param script the script file name in the directory
     * @return the exit status
     * @throws IOException          if the script cannot be started
     * @throws InterruptedException if the wait is interrupted
     */
    private static int bash(Path work, String script) throws IOException, InterruptedException {
        return new ProcessBuilder("bash", script).directory(work.toFile())
                .redirectErrorStream(true)
                .redirectOutput(work.resolve(script.replace(".sh", ".log")).toFile()).start().waitFor();
    }

    /**
     * Returns the chunks that the rows of a file of bunsetsu data come from: its {@code source} column.
     *
     * @param file a file of bunsetsu data with a heading line
     * @return the chunk names, such as {@code wiki_0000010.tsv}
     * @throws IOException if the file cannot be read
     */
    static Set<String> chunksOf(Path file) throws IOException {
        Set<String> chunks = new HashSet<>();
        for (ContextDataBuilder.Row row : ContextDataBuilder.rowsOf(file)) {
            if (CHUNK_NAME.matcher(row.source()).matches()) {
                chunks.add(row.source());
            }
        }
        return chunks;
    }

    /**
     * Returns the options of {@code build-context-data} of strategy 2, those of {@code train_units.sbatch}:
     * {@code --context-chars 100 --empty-percent 20 --partial-end-percent 20 --partial-start-percent 20
     * --hiragana-source}.
     *
     * @return the options
     */
    public static ContextDataBuilder.Options contextOptions() {
        ContextDataBuilder.Options options = new ContextDataBuilder.Options();
        options.contextChars = 100;
        options.emptyPercent = 20;
        options.partialEndPercent = 20;
        options.partialStartPercent = 20;
        options.hiraganaSource = true;
        return options;
    }

    /**
     * Step 8, hint data: puts dictionary hints in front of the sources of the context data. All four sets get
     * dictionary hints only. The files written are those of
     * {@link Strategy2DataLayout#hint(Purpose)}, {@link Strategy2DataLayout#hintTestA()} and
     * {@link Strategy2DataLayout#hintTestB()}; the input files are not changed.
     *
     * @param layout the places of the data
     * @return the numbers of rows written, in the order training, validation, test-A, test-B
     * @throws IOException if a file cannot be read or written
     */
    public static List<HintRows.Counts> hintData(Strategy2DataLayout layout) throws IOException {
        HintRows training = new HintRows(HintRows.loadHardWords(layout.hardWords(), HINT_FEWEST_CHARS),
                HINT_SHORTEST, HINT_MOST, HINT_MAX_LEN, 0);
        HintRows test = new HintRows(HintRows.loadHardWords(layout.hardWords(), HINT_FEWEST_CHARS),
                HINT_SHORTEST, HINT_MOST, HINT_MAX_LEN, 0);
        Files.createDirectories(layout.hint(Purpose.TRAIN).getParent());
        List<HintRows.Counts> counts = new ArrayList<>();
        counts.add(training.convertFile(layout.context(Purpose.TRAIN), layout.hint(Purpose.TRAIN), true, HINT_WORKERS));
        counts.add(training.convertFile(layout.context(Purpose.VALID), layout.hint(Purpose.VALID), true, HINT_WORKERS));
        counts.add(test.convertFile(layout.contextTestA(), layout.hintTestA(), false, HINT_WORKERS));
        counts.add(test.convertFile(layout.contextTestB(), layout.hintTestB(), false, HINT_WORKERS));
        return counts;
    }

    /**
     * Returns the files of a directory whose names match a pattern, in the order of their names.
     *
     * @param dir     the directory
     * @param pattern the pattern of the names
     * @return the files, or an empty list if the directory is not there
     * @throws IOException if the directory cannot be read
     */
    private static List<Path> list(Path dir, Pattern pattern) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> pattern.matcher(p.getFileName().toString()).matches()).sorted().toList();
        }
    }

    /**
     * Returns the purpose of a chunk of the dictionary-fixed bunsetsu data in strategy 2: {@link Purpose#EVAL} for a
     * chunk of test-A or test-B, {@link Purpose#VALID} when the CRC32 of its name modulo 100 is 0, and
     * {@link Purpose#TRAIN} otherwise.
     *
     * @param chunk           a chunk named {@code strategy2-wiki_NNNNNNN_pairs.tsv} or
     *                        {@code strategy2-fw_NNNNNNN_pairs.tsv}
     * @param benchmarkChunks the chunks of test-A and test-B, as {@code wiki_NNNNNNN.tsv}
     * @return the purpose of the chunk
     * @throws IllegalArgumentException if the file name is not the name of a chunk of strategy 2
     */
    static Purpose purposeOf(Path chunk, Set<String> benchmarkChunks) {
        String name = Strategy2DataLayout.chunkName(chunk);
        if (benchmarkChunks.contains(name.replace("_pairs.tsv", ".tsv"))) {
            return Purpose.EVAL;
        }
        return ContextDataBuilder.splitOf(name, 1, 0).equals("valid") ? Purpose.VALID : Purpose.TRAIN;
    }

    /**
     * Runs the steps of strategy 2 in order with the data sets under {@link Fineweb2DataLayout#DEFAULT_ROOT}.
     *
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if a step is interrupted
     */
    public static void run() throws IOException, InterruptedException {
        run(Fineweb2DataLayout.DEFAULT_ROOT);
    }

    /**
     * Runs the steps of strategy 2 in order. The Wikipedia chunks are those of step 2 of strategy 1, all of them; the
     * benchmark test data test-A is the one of step 6 of strategy 1, and test-B is
     * {@link Strategy2DataLayout#dictFixedBunsetsuTestB()}, made by {@link #writeTestB(Path, Path, Path, PrintStream)}.
     *
     * @param root the root directory, such as {@code ~/tmp/strategy2} for a test
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if a step is interrupted
     */
    public static void run(Path root) throws IOException, InterruptedException {
        Strategy2DataLayout layout = new Strategy2DataLayout(root);
        Strategy2 strategy2 = new Strategy2(layout);
        PairIntermediateChunks fineweb2 = strategy2.step2(layout.fineweb2PairIntermediateDir());
        PairIntermediateChunks wikipedia = strategy2.wikipediaChunks();
        BunsetsuChunks bunsetsu = strategy2.step4(wikipedia, fineweb2);
        DictFixedBunsetsuChunks fixed = strategy2.step5(bunsetsu);
        SplitDictFixedBunsetsuAB split = strategy2.step6(fixed, layout.dictFixedBunsetsuTestA(),
                layout.dictFixedBunsetsuTestB());
        SplitContextDataAB context = strategy2.step7(split);
        Checkpoint checkpoint = strategy2.step8(context);
        WeightFile weights = strategy2.step9(checkpoint);
        strategy2.step10(weights, context);
    }

    /**
     * Runs steps 6 to 8 on the dictionary-fixed bunsetsu data that is already there, all chunks that
     * {@link Strategy2DataLayout#dictFixedBunsetsuChunks()} finds: the readings of Qwen3.8 and their fixing are not
     * made again.
     *
     * @param root  the root directory of the data sets
     * @param testA the benchmark test data of Wikipedia, test-A
     * @param testB the benchmark test data of FineWeb-2, test-B
     * @param train whether to submit the training job after step 7
     * @return the context data
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if the training is interrupted
     */
    public static SplitContextDataAB runFromDictFixed(Path root, Path testA, Path testB, boolean train)
            throws IOException, InterruptedException {
        Strategy2DataLayout layout = new Strategy2DataLayout(root);
        Strategy2 strategy2 = new Strategy2(layout);
        DictFixedBunsetsuChunks fixed = new DictFixedBunsetsuChunks(layout.dictFixedBunsetsuChunks());
        SplitContextDataAB context = strategy2.step7(strategy2.step6(fixed, testA, testB));
        if (train) {
            strategy2.step8(context);
        }
        return context;
    }

    /**
     * Runs step 7 on the training data and the training-loss data that step 6 already wrote under {@code root}:
     * {@code ROOT/strategy2/4-dict-fixed-bunsetsu/strategy2-train.tsv} and {@code strategy2-valid.tsv}.
     *
     * @param root  the root directory of the data sets
     * @param testA the benchmark test data of Wikipedia, test-A
     * @param testB the benchmark test data of FineWeb-2, test-B
     * @return the context data
     * @throws IOException if a file cannot be read or written
     */
    public static SplitContextDataAB runStep7(Path root, Path testA, Path testB) throws IOException {
        Strategy2DataLayout layout = new Strategy2DataLayout(root);
        return new Strategy2(layout).step7(new SplitDictFixedBunsetsuAB(layout.dictFixedBunsetsu(Purpose.TRAIN),
                layout.dictFixedBunsetsu(Purpose.VALID), testA, testB));
    }

    /**
     * Scores the hypotheses of one system on one benchmark with {@link ScoreConversionsOp} (strict and loose, every
     * band, without the boundary column, without times).
     *
     * @param system     the name of the system, the {@code system} column of the table
     * @param benchmark  the benchmark name
     * @param selected   the reference rows that are scored
     * @param hypotheses the outputs of the system for those rows
     * @param metrics    the metrics table to write
     * @throws IOException if a file cannot be read or written, or the scoring fails
     */
    private static void scoreHypotheses(String system, String benchmark, Path selected, Path hypotheses,
            Path metrics) throws IOException {
        try {
            int status = new ScoreConversionsOp().run(new String[] {"--system", system, "--benchmark", benchmark,
                    "--reference", selected.toString(), "--hypotheses", hypotheses.toString(), "--output",
                    metrics.toString(), "--no-boundary"});
            if (status != 0) {
                throw new IOException("score-conversions ended with status " + status);
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("score-conversions failed: " + e.getMessage(), e);
        }
    }

    /**
     * Step 10: measures the conversion accuracy of the C++ engine with the weight file on the benchmark test data of
     * Wikipedia (test-A) and of FineWeb-2 (test-B), all rows, in {@link #EVALUATION_PROCESSES} process each. Mozc and
     * Anthy are not run again: their tables of the same rows, scored with the same program, are taken from
     * step 10 of strategy 1 ({@link #strategy1Table(Path, String, String)}) and put in the table. The table
     * {@code metrics-strategy2-v2.tsv} (the columns are those of {@link ScoreConversionsOp}) and the files of the run
     * are in {@code ROOT/evaluation/strategy2/}. This must be run where the engine program
     * {@code ROOT/evaluation/bin/conversion-dump}, the weight file and both test files are.
     *
     * @param weights the weight file, from {@link #step9(Checkpoint)}
     * @param context the context data, from {@link #step7(SplitDictFixedBunsetsuAB)}; its benchmark test data are used
     * @return the table of the accuracy
     * @throws IOException          if a file cannot be read or written, or a conversion fails
     * @throws InterruptedException if the wait for the engine is interrupted
     */
    public AccuracyTable step10(WeightFile weights, SplitContextDataAB context)
            throws IOException, InterruptedException {
        Path evaluation = layout.evaluationDir();
        Path out = evaluation.resolve("strategy2");
        EngineEvaluation evaluate = new EngineEvaluation(out, evaluation.resolve("bin/conversion-dump"),
                EVALUATION_PROCESSES);
        Map<String, Path> benchmarks = new LinkedHashMap<>();
        benchmarks.put("test-A", context.benchmarkTestA());
        benchmarks.put("test-B", context.benchmarkTestB());
        List<Path> tables = new ArrayList<>();
        for (Map.Entry<String, Path> benchmark : benchmarks.entrySet()) {
            tables.add(evaluate.evaluateEngine(RUN_NAME, weights.file(), weights.tokenizer(), benchmark.getKey(),
                    benchmark.getValue(), 0, -1));
            for (String system : List.of("mozc", "anthy")) {
                tables.add(strategy1Table(evaluation, system, benchmark.getKey()));
            }
        }
        Path metrics = out.resolve("metrics-strategy2-v2.tsv");
        EngineEvaluation.combine(tables, metrics);
        return new AccuracyTable(metrics);
    }

    /**
     * Step 10 with zenz alone: scores the outputs of zenz alone (in {@code ROOT/evaluation/zenz/out/}) in the same
     * way as Zenzai, writes {@code zenz__BENCHMARK.full.hypotheses.tsv} (the form of the one of Mozc) and
     * {@code zenz__BENCHMARK.metrics.tsv} next to them, the numbers of the rows that were skipped to
     * {@code skipped.tsv}, and the table of the systems of {@link #ZENZ_TABLE_SYSTEMS} to
     * {@code ROOT/evaluation/strategy2/metrics-strategy2-with-zenz.tsv}. The table with Zenzai is not changed. A
     * skipped row has an empty output and is counted as wrong.
     *
     * @return the combined table
     * @throws IOException if a file cannot be read or written
     */
    public AccuracyTable step10Zenz() throws IOException {
        Path evaluation = layout.evaluationDir();
        Path zenz = evaluation.resolve("zenz");
        Path strategy2 = evaluation.resolve("strategy2");
        Map<String, Path> tables = new LinkedHashMap<>();
        StringBuilder skippedRows = new StringBuilder("benchmark\trow\treading_code_points\n");
        for (String benchmark : List.of("test-A", "test-B")) {
            Path selected = strategy2.resolve("strategy2-v2__" + benchmark + ".full.selected.tsv");
            List<ZenzaiRow> rows = zenzaiRows(selected);
            List<Integer> skipped = new ArrayList<>();
            Map<Integer, String> outputs = zenzOutputs(zenz.resolve("out"), benchmark, skipped);
            if (outputs.size() + skipped.size() != rows.size()) {
                throw new IOException("zenz alone has " + (outputs.size() + skipped.size()) + " rows of " + benchmark
                        + ", the benchmark has " + rows.size());
            }
            skipped.stream().sorted().forEach(row -> skippedRows.append(benchmark).append('\t').append(row)
                    .append('\t').append(rows.get(row).reading().codePointCount(0, rows.get(row).reading().length()))
                    .append('\n'));
            Path hypotheses = zenz.resolve("zenz__" + benchmark + ".full.hypotheses.tsv");
            zenzaiWriteHypotheses(rows, outputs, hypotheses);
            Path metrics = zenz.resolve("zenz__" + benchmark + ".metrics.tsv");
            scoreHypotheses("zenz", benchmark, selected, hypotheses, metrics);
            tables.put("zenz/" + benchmark, metrics);
        }
        Files.writeString(zenz.resolve("skipped.tsv"), skippedRows.toString(), StandardCharsets.UTF_8);
        List<Path> ordered = new ArrayList<>();
        for (String system : ZENZ_TABLE_SYSTEMS) {
            for (String benchmark : List.of("test-A", "test-B")) {
                if (system.equals("zenz")) {
                    ordered.add(tables.get("zenz/" + benchmark));
                } else if (system.equals("zenzai")) {
                    ordered.add(evaluation.resolve("zenzai").resolve("zenzai__" + benchmark + ".metrics.tsv"));
                } else if (system.equals("strategy2-v2")) {
                    ordered.add(strategy2.resolve(system + "__" + benchmark + ".full.metrics.tsv"));
                } else {
                    ordered.add(strategy1Table(evaluation, system, benchmark));
                }
            }
        }
        Path metrics = strategy2.resolve("metrics-strategy2-with-zenz.tsv");
        EngineEvaluation.combine(ordered, metrics);
        return new AccuracyTable(metrics);
    }

    /**
     * Step 10 with Zenzai: scores the outputs of Zenzai (in {@code ROOT/evaluation/zenzai/out/}) with
     * {@link ScoreConversionsOp}, in the same way as Mozc and Anthy (strict and loose, every band, without the
     * boundary column, without times), and writes {@code ROOT/evaluation/strategy2/metrics-strategy2-with-zenzai.tsv}
     * with the systems of {@link #ZENZAI_TABLE_SYSTEMS}. The tables of the other four systems are those of
     * {@link #step10(WeightFile, SplitContextDataAB)} and of step 10 of strategy 1
     * ({@link #strategy1Table(Path, String, String)}); the table
     * {@code metrics-strategy1-vs-2.tsv} is not changed. A row that Zenzai crashed on has an empty output and is
     * counted as wrong (listed in {@code crashes.tsv}).
     *
     * @return the combined table
     * @throws IOException if a file cannot be read or written
     */
    public AccuracyTable step10Zenzai() throws IOException {
        Path evaluation = layout.evaluationDir();
        Path zenzai = evaluation.resolve("zenzai");
        Path strategy2 = evaluation.resolve("strategy2");
        Map<String, Path> tables = new LinkedHashMap<>();
        for (String benchmark : List.of("test-A", "test-B")) {
            Path selected = strategy2.resolve("strategy2-v2__" + benchmark + ".full.selected.tsv");
            List<ZenzaiRow> rows = zenzaiRows(selected);
            Path hypotheses = zenzai.resolve("zenzai__" + benchmark + ".full.hypotheses.tsv");
            zenzaiWriteHypotheses(rows, zenzaiOutputs(zenzai.resolve("out"), benchmark), hypotheses);
            Path metrics = zenzai.resolve("zenzai__" + benchmark + ".metrics.tsv");
            try {
                int status = new ScoreConversionsOp().run(new String[] {"--system", "zenzai", "--benchmark",
                        benchmark, "--reference", selected.toString(), "--hypotheses", hypotheses.toString(),
                        "--output", metrics.toString(), "--no-boundary"});
                if (status != 0) {
                    throw new IOException("score-conversions ended with status " + status);
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("score-conversions failed: " + e.getMessage(), e);
            }
            tables.put("zenzai/" + benchmark, metrics);
        }
        List<Path> ordered = new ArrayList<>();
        for (String system : ZENZAI_TABLE_SYSTEMS) {
            for (String benchmark : List.of("test-A", "test-B")) {
                if (system.equals("zenzai")) {
                    ordered.add(tables.get("zenzai/" + benchmark));
                } else if (system.equals("strategy2-v2")) {
                    ordered.add(strategy2.resolve(system + "__" + benchmark + ".full.metrics.tsv"));
                } else {
                    ordered.add(strategy1Table(evaluation, system, benchmark));
                }
            }
        }
        Path metrics = strategy2.resolve("metrics-strategy2-with-zenzai.tsv");
        EngineEvaluation.combine(ordered, metrics);
        return new AccuracyTable(metrics);
    }

    /**
     * Returns the metrics table that step 10 of strategy 1 made of a system: {@code SYSTEM__BENCHMARK.full.metrics.tsv}
     * in the evaluation directory. When it is not there, the table is the one in {@code full/final/}, where the tables
     * of the first evaluation (2026-12-21, scored by hand with the same program) are.
     *
     * @param evaluation the evaluation directory, {@code ROOT/evaluation}
     * @param system     the name of the system, such as {@code mozc}
     * @param benchmark  {@code test-A} or {@code test-B}
     * @return the table; it may not exist in either place
     */
    static Path strategy1Table(Path evaluation, String system, String benchmark) {
        Path made = evaluation.resolve(system + "__" + benchmark + ".full.metrics.tsv");
        return Files.exists(made) ? made
                : evaluation.resolve("full/final").resolve(system + "__" + benchmark + ".metrics.tsv");
    }

    /**
     * Step 2: takes the samples {@link #SAMPLES} of FineWeb-2 as hiragana-kanji pair intermediate data.
     *
     * <p>Each sample is written to its own directory {@code outDir/<sample>/}: the chunks {@code fw_NNNNNNN.tsv},
     * {@code provenance.tsv} (the web page of each sentence) and {@code source.tsv}. Before each sample after the
     * first, the directory {@code outDir/excl/} is given the links to the chunks of the sample before it and the rows
     * of its {@code provenance.tsv}, and is passed as {@code --exclude}, so that no document and no sentence is in two
     * samples. A sample whose directory has {@code DONE} is not taken again.</p>
     *
     * @param outDir the directory of the samples
     * @return the chunks of all samples
     * @throws IOException if a sample cannot be taken or written
     */
    public PairIntermediateChunks step2(Path outDir) throws IOException {
        Path exclude = outDir.resolve("excl");
        Files.createDirectories(exclude);
        List<Path> chunks = new ArrayList<>();
        Sample previous = null;
        for (Sample sample : SAMPLES) {
            if (previous != null) {
                addToExclude(exclude, outDir.resolve(previous.name()));
            }
            Path dir = outDir.resolve(sample.name());
            if (!Files.exists(dir.resolve("DONE"))) {
                int status;
                try {
                    status = new SelectPagesOp().run(sample.selectPagesArguments(dir, previous == null ? null : exclude));
                } catch (IOException | RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException("select-pages failed for the sample " + sample.name(), e);
                }
                if (status != 0) {
                    throw new IOException("select-pages ended with status " + status + " for the sample "
                            + sample.name());
                }
                Files.writeString(dir.resolve("DONE"), sample.toString() + "\n");
            }
            chunks.addAll(list(dir, CHUNK_NAME));
            previous = sample;
        }
        logger.info("Step 2 has " + chunks.size() + " chunks of " + SAMPLES.size() + " samples in " + outDir);
        return new PairIntermediateChunks(List.copyOf(chunks));
    }

    /**
     * Step 4: takes the bunsetsu data that Qwen3.8 wrote on B200 for the chunks of Wikipedia and FineWeb-2.
     *
     * <p>Qwen3.8 is not run here: the readings that the Qwen3.8 job wrote are where
     * {@link Strategy2DataLayout#bunsetsuChunk(Path)} places them, such as
     * {@code ROOT/wikipedia/3-bunsetsu/strategy2-wiki_0000010_pairs.tsv} for the chunk {@code wiki_0000010.tsv}. This
     * step checks that every chunk has its bunsetsu data there.</p>
     *
     * @param wikipedia the chunks of Wikipedia, from {@link #wikipediaChunks()}
     * @param fineweb2  the chunks of FineWeb-2, from {@link #step2(Path)}
     * @return the bunsetsu data of all chunks
     * @throws IOException if the bunsetsu data of a chunk is not there
     */
    public BunsetsuChunks step4(PairIntermediateChunks wikipedia, PairIntermediateChunks fineweb2) throws IOException {
        List<Path> bunsetsu = new ArrayList<>();
        int missing = 0;
        for (List<Path> chunks : List.of(wikipedia.chunks(), fineweb2.chunks())) {
            for (Path chunk : chunks) {
                Path file = layout.bunsetsuChunk(chunk);
                if (Files.exists(file)) {
                    bunsetsu.add(file);
                } else {
                    missing++;
                }
            }
        }
        if (missing > 0) {
            throw new IOException("The bunsetsu data of " + missing + " chunks is not in 3-bunsetsu/");
        }
        logger.info("Step 4 has the bunsetsu data of " + bunsetsu.size() + " chunks");
        return new BunsetsuChunks(List.copyOf(bunsetsu));
    }

    /**
     * Step 5: makes the dictionary-fixed bunsetsu data, as step 5 of strategy 1 does, for the chunks that do not have
     * it yet where {@link Strategy2DataLayout#dictFixedBunsetsuChunk(Path)} places it. The chunks that have it are
     * not fixed again.
     *
     * <p>The chunks of each origin are fixed together, and the changed readings of each origin are written to
     * {@link Strategy2DataLayout#changes(Path)}, {@code strategy2-changes.tsv} next to the chunks.</p>
     *
     * @param bunsetsu the bunsetsu data, from {@link #step4(PairIntermediateChunks, PairIntermediateChunks)}
     * @return the dictionary-fixed bunsetsu data of all chunks
     * @throws IOException          if a dictionary or a chunk cannot be read, or a chunk cannot be written
     * @throws InterruptedException if a dictionary download is interrupted
     */
    public DictFixedBunsetsuChunks step5(BunsetsuChunks bunsetsu) throws IOException, InterruptedException {
        List<Path> fixed = new ArrayList<>();
        Map<Path, List<Path>> toFix = new TreeMap<>();
        int toFixCount = 0;
        for (Path chunk : bunsetsu.chunks()) {
            Path file = layout.dictFixedBunsetsuChunk(chunk);
            fixed.add(file);
            if (!Files.exists(file)) {
                toFix.computeIfAbsent(file.getParent(), dir -> new ArrayList<>()).add(chunk);
                toFixCount++;
            }
        }
        logger.info("Step 5: " + (fixed.size() - toFixCount) + " chunks are fixed already, " + toFixCount
                + " to fix");
        if (!toFix.isEmpty()) {
            ReadingDictionaries dicts = layout.ensureReadingDictionaries();
            try (SudachiSegmenter.Loaded sudachi = new SudachiSegmenter.Loaded(dicts.sudachiDict())) {
                for (Map.Entry<Path, List<Path>> origin : toFix.entrySet()) {
                    CleanReadingsOp.execute(origin.getValue(), origin.getKey(),
                            layout.changes(origin.getValue().get(0)), dicts.kanjidic(), dicts.jmdict(),
                            CLEAN_READINGS_WORKERS, 0, sudachi::newSegmenter, System.out);
                }
            } catch (IOException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Step 5 failed", e);
            }
        }
        return new DictFixedBunsetsuChunks(List.copyOf(fixed));
    }

    /**
     * Step 6: splits the dictionary-fixed bunsetsu data of Wikipedia and FineWeb-2 into the training data and the
     * training-loss data. The benchmark test data are test-A and test-B, which are fixed and not made here.
     *
     * <p>The chunks of test-A and test-B (the {@code source} column of their rows) are left out by name: the 83
     * Wikipedia chunks of test-A are in the dictionary-fixed bunsetsu data, the chunks of test-B are not. Of the other
     * chunks, those whose name without {@code strategy2-}, {@code <chunk>_pairs.tsv}, has a CRC32 of 0 modulo 100 are
     * the training-loss data and the rest are the training data; the training-loss data of strategy 1 is therefore in that of strategy 2. The
     * rows whose sentence is a sentence of test-A or test-B are removed from both, so that a benchmark sentence is
     * never learned.</p>
     *
     * <p>The training data is {@code ROOT/strategy2/4-dict-fixed-bunsetsu/strategy2-train.tsv} and the training-loss
     * data {@code strategy2-valid.tsv} next to it: the heading line and then the rows of the chunks, in the order of
     * the chunk file names. They have the rows of both Wikipedia and FineWeb-2.</p>
     *
     * @param fixed the dictionary-fixed bunsetsu data, from {@link #step5(BunsetsuChunks)}
     * @param testA the benchmark test data of Wikipedia, test-A
     * @param testB the benchmark test data of FineWeb-2, test-B
     * @return the training data, the training-loss data, test-A and test-B
     * @throws IOException if a file cannot be read or written
     */
    public SplitDictFixedBunsetsuAB step6(DictFixedBunsetsuChunks fixed, Path testA, Path testB) throws IOException {
        BunsetsuRows.logIfSame(testA, WikipediaDataLayout.TEST_A, WikipediaDataLayout.TEST_A_SHA256);
        BunsetsuRows.logIfSame(testB, WikipediaDataLayout.TEST_B, WikipediaDataLayout.TEST_B_SHA256);
        Set<String> benchmarkChunks = chunksOf(testA);
        benchmarkChunks.addAll(chunksOf(testB));
        Set<String> benchmarkSentences = BunsetsuRows.sentencesOf(testA);
        benchmarkSentences.addAll(BunsetsuRows.sentencesOf(testB));
        List<Path> sorted = new ArrayList<>(fixed.chunks());
        sorted.sort(Comparator.comparing(chunk -> chunk.getFileName().toString()));
        ChunksByPurpose chunks = ChunksByPurpose.of(sorted, chunk -> purposeOf(chunk, benchmarkChunks));
        logger.info("Step 6: " + chunks.training().size() + " training chunks, " + chunks.trainingLoss().size()
                + " training-loss chunks, " + chunks.benchmarkTest().size() + " chunks of test-A and test-B left out");
        SplitDictFixedBunsetsuAB split = new SplitDictFixedBunsetsuAB(layout.dictFixedBunsetsu(Purpose.TRAIN),
                layout.dictFixedBunsetsu(Purpose.VALID), testA, testB);
        Files.createDirectories(split.training().getParent());
        BunsetsuRows.concatenate(chunks.training(), split.training(), benchmarkSentences);
        BunsetsuRows.concatenate(chunks.trainingLoss(), split.trainingLoss(), benchmarkSentences);
        return split;
    }

    /**
     * Step 7: makes the context data of the training data, the training-loss data and test-B. The context data of
     * test-A is the one made by step 7 of strategy 1, {@link Strategy2DataLayout#contextTestA()}: it is not made
     * again.
     *
     * <p>The options are those of the earlier trainings on B200 ({@code train_units.sbatch}): 100 characters of
     * context, 20 percent of the rows with no context, and 20 percent of the training rows with a twin that stops
     * inside the kana tail of the last bunsetsu and 20 percent with one that starts inside it. The readings are made
     * hiragana. The training data and the training-loss data are written to
     * {@code ROOT/strategy2/5-context/strategy2-train.tsv} and {@code strategy2-valid.tsv}, and test-B to
     * {@code ROOT/fineweb2/5-context/strategy2-eval.tsv}.</p>
     *
     * @param split the dictionary-fixed bunsetsu data, from {@link #step6(DictFixedBunsetsuChunks, Path, Path)}
     * @return the context data
     * @throws IOException if a file cannot be read or written
     */
    public SplitContextDataAB step7(SplitDictFixedBunsetsuAB split) throws IOException {
        SplitContextDataAB context = new SplitContextDataAB(layout.context(Purpose.TRAIN),
                layout.context(Purpose.VALID), layout.contextTestA(), layout.contextTestB());
        Files.createDirectories(context.training().getParent());
        Files.createDirectories(context.benchmarkTestB().getParent());
        ContextDataBuilder.Options options = contextOptions();
        ContextDataBuilder.buildSplit(split.training(), "train", context.training(), options, System.out);
        ContextDataBuilder.buildSplit(split.trainingLoss(), "valid", context.trainingLoss(), options, System.out);
        ContextDataBuilder.buildSplit(split.benchmarkTestB(), "test", context.benchmarkTestB(), options, System.out);
        return context;
    }

    /**
     * Step 8: trains the model {@value #RUN_NAME} on B200 with {@link #TRAINING_JOB}, and waits until it ends. This
     * must be run on at022vm02, where {@code sbatch} submits to the B200 nodes.
     *
     * @param context the context data, from {@link #step7(SplitDictFixedBunsetsuAB)}; its training data and
     *                training-loss data are used
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the job cannot be submitted or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public Checkpoint step8(SplitContextDataAB context) throws IOException, InterruptedException {
        return TRAINING_JOB.submitAndWait(context.training(), context.trainingLoss());
    }

    /**
     * Step 8 of version 4: trains the model {@value #HINT_RUN_NAME} on B200 with {@link #HINT_TRAINING_JOB}, on the
     * hint data, and waits until it ends. This must be run on at022vm02, where {@code sbatch} submits to the B200
     * nodes.
     *
     * @param layout the places of the data
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the job cannot be submitted or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public static Checkpoint step8Hint(Strategy2DataLayout layout) throws IOException, InterruptedException {
        return HINT_TRAINING_JOB.submitAndWait(layout.hint(Purpose.TRAIN), layout.hint(Purpose.VALID));
    }

    /**
     * Step 9: converts the checkpoint into the weight file that SLM-IME reads, with {@link WeightExporter}, as
     * {@link Strategy1#step9(Checkpoint)} does. This must be run on at022vm02, where the checkpoint and
     * {@code export_weights.py} are.
     *
     * @param checkpoint the checkpoint, from {@link #step8(SplitContextDataAB)}
     * @return the weight file and the character table of the model
     * @throws IOException          if the conversion fails
     * @throws InterruptedException if the wait for the conversion is interrupted
     */
    public WeightFile step9(Checkpoint checkpoint) throws IOException, InterruptedException {
        return WeightExporter.export(TRAINING_JOB, checkpoint, Strategy1.CONTEXT_CHARS);
    }

    /**
     * Turns every hiragana letter (U+3041 to U+3096) into katakana and leaves all other characters as they are.
     *
     * @param text the text
     * @return the text in katakana
     */
    public static String toKatakana(String text) {
        StringBuilder sb = new StringBuilder();
        text.codePoints().forEach(c -> sb.appendCodePoint(c >= HIRAGANA_FIRST && c <= HIRAGANA_LAST
                ? c + KATAKANA_OFFSET : c));
        return sb.toString();
    }

    /**
     * Returns all chunks of the hiragana-kanji pair intermediate data of Wikipedia, made by step 2 of strategy 1.
     *
     * @return the 50,586 chunks of the dump of 2026-07-01
     * @throws IOException if there is no chunk; run step 2 of strategy 1 first
     */
    public PairIntermediateChunks wikipediaChunks() throws IOException {
        Path dir = layout.wikipediaPairIntermediateDir();
        List<Path> chunks = list(dir, CHUNK_NAME);
        if (chunks.isEmpty()) {
            throw new IOException("No Wikipedia chunk in " + dir + "; run step 2 of strategy 1");
        }
        return new PairIntermediateChunks(chunks);
    }

    /**
     * Writes the benchmark test data of FineWeb-2, test-B: the rows of the fixed test chunks chosen to follow the
     * distribution of the sentence lengths of test-A. The file is the same as the published test-B when the inputs
     * are those of 2026-12-16; this is logged.
     *
     * @param fixedTestChunks the dictionary-fixed bunsetsu data of the 167 test chunks {@code fw_0900000} to
     *                        {@code fw_0900166}
     * @param testA           test-A
     * @param out             the file to write
     * @param report          where {@code sample-by-length} prints its report
     * @return {@code out}
     * @throws IOException if a file cannot be read or written
     * @throws IllegalStateException if {@code sample-by-length} ends with a status other than 0
     */
    public static Path writeTestB(Path fixedTestChunks, Path testA, Path out, PrintStream report) throws IOException {
        int status = new SampleByLengthOp().run(new String[] {testA.toString(), fixedTestChunks.toString(),
            out.toString(), "--seed", Long.toString(TEST_B_SEED), "--min-rows", Long.toString(TEST_B_MIN_ROWS)},
                report);
        if (status != 0) {
            throw new IllegalStateException("sample-by-length ended with status " + status);
        }
        BunsetsuRows.logIfSame(out, WikipediaDataLayout.TEST_B, WikipediaDataLayout.TEST_B_SHA256);
        return out;
    }

    /**
     * The shell script that builds Zenzai in a work directory: the commands of the recipe of the earlier experiment, made
     * from the constants above. It installs the tools, takes the package at {@link #ZENZAI_COMMIT}, puts the
     * llama.cpp shared libraries and the model in the package directory (the sha256 of both are checked), and
     * builds {@code CliTool} with the trait {@code ZenzaiCPU}. The tools are installed with {@code apt-get} only when
     * the script runs as root (as in a container); elsewhere they must be there already (git, wget, unzip, cmake,
     * ninja, Swift 6.4).
     *
     * @param work the work directory; the package is {@code work/pkg}
     * @return the script
     */
    public static String zenzaiBuildScript(String work) {
        return String.join("\n",
                "set -e",
                "mkdir -p " + work,
                "cd " + work,
                "if [ \"$(id -u)\" = 0 ]; then apt-get update -qq && apt-get install -y -qq"
                        + " wget unzip cmake ninja-build git ca-certificates; fi",
                "git clone " + ZENZAI_REPOSITORY + " pkg",
                "cd pkg",
                "git checkout " + ZENZAI_COMMIT,
                "git submodule update --init --recursive",
                "wget -q " + LLAMA_URL,
                "echo \"" + LLAMA_SHA256 + "  llama-" + LLAMA_RELEASE + "-bin-ubuntu-x64.zip\" | sha256sum -c -",
                "unzip -q -o llama-" + LLAMA_RELEASE + "-bin-ubuntu-x64.zip",
                "cp build/bin/lib*.so .",
                "wget -q -O " + ZENZAI_MODEL_FILE + " " + ZENZAI_MODEL_URL,
                "echo \"" + ZENZAI_MODEL_SHA256 + "  " + ZENZAI_MODEL_FILE + "\" | sha256sum -c -",
                zenzaiSwiftBuildCommand(),
                "");
    }

    /**
     * Operation 2 of the plan, the check of the build: converts the first {@code count} items of the input of the
     * earlier experiment through {@link #zenzaiEvaluateCommand(String, String)} and compares the outputs with the
     * earlier output of the same items.
     *
     * @param host     where Zenzai is built
     * @param items    the earlier input ({@code fw_items.json})
     * @param previous the earlier output ({@code fw_zenzai-v3.2-small.json})
     * @param count    the number of items, 100
     * @return the numbers of the items whose output differs (empty when all are the same)
     * @throws IOException          if a file cannot be read or the command fails
     * @throws InterruptedException if the call is interrupted
     */
    public static List<Integer> zenzaiCheck(ZenzaiHost host, Path items, Path previous, int count)
            throws IOException, InterruptedException {
        ObjectMapper mapper = new ObjectMapper();
        List<Map<String, Object>> first = new ArrayList<>();
        for (JsonNode item : mapper.readTree(Files.readString(items, StandardCharsets.UTF_8))) {
            if (first.size() < count) {
                first.add(zenzaiItem(item.path("index").asInt(), item.path("context_text").asText(),
                        item.path("input").asText(), item.path("expected_output").path(0).asText()));
            }
        }
        String json = mapper.writeValueAsString(first);
        host.write("check-in.json", json);
        ZenzaiResult run = host.run(zenzaiEvaluateCommand("check-in.json", "check-out.json"));
        if (run.status() != 0) {
            throw new IOException("CliTool ended with status " + run.status() + ": " + run.output());
        }
        Map<Integer, String> now = new TreeMap<>();
        for (JsonNode item : mapper.readTree(zenzaiConvertOutput(json, host.read("check-out.json")))) {
            now.put(item.path("index").asInt(), item.path("output").asText(""));
        }
        Map<Integer, String> before = new TreeMap<>();
        for (JsonNode item : mapper.readTree(Files.readString(previous, StandardCharsets.UTF_8))) {
            before.put(item.path("index").asInt(), item.path("output").asText(""));
        }
        List<Integer> differ = new ArrayList<>();
        for (Map<String, Object> item : first) {
            int index = (Integer) item.get("index");
            if (!now.getOrDefault(index, "").equals(before.getOrDefault(index, ""))) {
                differ.add(index);
            }
        }
        return differ;
    }

    /**
     * Operation 3, end: the files that ended abnormally (named in {@code failed.txt}) are passed through
     * {@code CliTool} again one row at a time; a row that ends abnormally gets the empty output and is written to
     * {@code crashes.tsv} (benchmark, row number, length of the reading in code points), next to {@code outDir}.
     * The output of {@code CliTool} of every file is turned into the output of the benchmark
     * ({@link #zenzaiConvertOutput}) and written to {@code outDir}.
     *
     * <p>The outputs are first copied to the directory {@code outDir-raw} next to {@code outDir}; a host may require
     * that it does not exist yet.</p>
     *
     * @param host   where Zenzai was run
     * @param inDir  the local directory of the input files
     * @param outDir the local directory for the output files
     * @return the number of rows that crashed
     * @throws IOException          if a file cannot be read or written or a command fails
     * @throws InterruptedException if the call is interrupted
     */
    public static int zenzaiCollect(ZenzaiHost host, Path inDir, Path outDir)
            throws IOException, InterruptedException {
        ObjectMapper mapper = new ObjectMapper();
        Set<String> failed = new HashSet<>(List.of(host.read("failed.txt").split("\n")));
        Files.createDirectories(outDir);
        Path staging = outDir.resolveSibling(outDir.getFileName() + "-raw");
        host.copyOutputs(staging);
        StringBuilder crashes = new StringBuilder("benchmark\trow\treading_code_points\n");
        int crashed = 0;
        List<Path> inputs;
        try (Stream<Path> files = Files.list(inDir)) {
            inputs = files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
        }
        for (Path input : inputs) {
            String name = input.getFileName().toString();
            String inputJson = Files.readString(input, StandardCharsets.UTF_8);
            if (!failed.contains(name)) {
                Files.writeString(outDir.resolve(name), zenzaiConvertOutput(inputJson,
                        Files.readString(staging.resolve(name), StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
                continue;
            }
            String benchmark = name.substring(0, name.lastIndexOf('-'));
            List<JsonNode> merged = new ArrayList<>();
            for (JsonNode item : mapper.readTree(inputJson)) {
                String single = mapper.writeValueAsString(List.of(item));
                host.write("one-in.json", single);
                host.run("rm -f one-out.json");
                ZenzaiResult run = host.run(zenzaiEvaluateCommand("one-in.json", "one-out.json"));
                if (run.status() == 0) {
                    merged.add(mapper.readTree(zenzaiConvertOutput(single, host.read("one-out.json"))).get(0));
                } else {
                    crashed++;
                    String reading = item.path("query").asText("");
                    crashes.append(benchmark).append('\t').append(item.path("index").asInt()).append('\t')
                            .append(reading.codePointCount(0, reading.length())).append('\n');
                    Map<String, Object> empty = new LinkedHashMap<>();
                    empty.put("index", item.path("index").asInt());
                    empty.put("output", "");
                    merged.add(mapper.valueToTree(empty));
                }
            }
            Files.writeString(outDir.resolve(name), mapper.writeValueAsString(merged), StandardCharsets.UTF_8);
        }
        Files.writeString(outDir.toAbsolutePath().getParent().resolve("crashes.tsv"), crashes.toString(), StandardCharsets.UTF_8);
        return crashed;
    }

    /**
     * Turns the output of {@code CliTool evaluate} into the output of the benchmark: one object per row with
     * {@code index} (taken from the input item of the same position) and {@code output}, the best candidate (the first
     * of {@code outputs}; empty when the library returned none).
     *
     * @param inputJson  the input of {@code CliTool evaluate}
     * @param resultJson the output of {@code CliTool evaluate}
     * @return the JSON text, an array of {@code {"index": n, "output": "..."}}
     * @throws IOException if a JSON cannot be read or written
     */
    public static String zenzaiConvertOutput(String inputJson, String resultJson) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode input = mapper.readTree(inputJson);
        JsonNode results = mapper.readTree(resultJson).path("items");
        List<Map<String, Object>> converted = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", input.get(i).path("index").asInt());
            entry.put("output", results.path(i).path("outputs").path(0).path("text").asText(""));
            converted.add(entry);
        }
        return mapper.writeValueAsString(converted);
    }

    /**
     * The command that converts one input file with {@code CliTool evaluate}, to be run in the package directory.
     *
     * @param in  the input file (JSON array of {@code index}, {@code context_text}, {@code input})
     * @param out the output file (JSON array of {@code index}, {@code output})
     * @return the command
     */
    public static String zenzaiEvaluateCommand(String in, String out) {
        return "LD_LIBRARY_PATH=. .build/release/CliTool evaluate " + in + " --zenz " + ZENZAI_MODEL_FILE
                + " --config_zenzai_inference_limit " + ZENZAI_INFERENCE_LIMIT + " --output " + out;
    }

    /**
     * The name of the input file (and of the output file) that holds a row: {@code test-A-00000.json} for rows 0
     * to 99 of test-A.
     *
     * @param benchmark the benchmark name
     * @param file      the file number, from 0
     * @return the file name
     */
    public static String zenzaiFileName(String benchmark, int file) {
        return String.format("%s-%05d.json", benchmark, file);
    }

    /**
     * One item of the input of {@code CliTool evaluate}: {@code query} (the reading in katakana), {@code answer}
     * (the reference without bunsetsu marks) and {@code left_context} (the context of the source). The recipe of the
     * earlier experiment does not record how its input was made from its item file ({@code fw_items.json}); this
     * mapping is a reconstruction, which the check of {@link #zenzaiCheck(ZenzaiHost, Path, Path, int)} confirms.
     * The field {@code index} is not read by {@code CliTool}; it keeps the number of the row in the benchmark in the
     * file.
     *
     * @param index   the number of the row in the benchmark
     * @param context the context
     * @param reading the reading in hiragana or katakana (it is made katakana)
     * @param target  the reference, with or without bunsetsu marks
     * @return the item
     */
    public static Map<String, Object> zenzaiItem(int index, String context, String reading, String target) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("index", index);
        item.put("query", toKatakana(reading));
        item.put("answer", List.of(target.replace("|", "")));
        item.put("tag", List.of());
        item.put("left_context", context);
        return item;
    }

    /**
     * The JSON that {@code CliTool evaluate} reads for a part of the rows, made of {@link #zenzaiItem} items.
     *
     * @param rows  the rows of the benchmark
     * @param first the first row
     * @param count the number of rows
     * @return the JSON text
     * @throws IOException if the JSON cannot be written
     */
    public static String zenzaiItems(List<ZenzaiRow> rows, int first, int count) throws IOException {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = first; i < Math.min(rows.size(), first + count); i++) {
            ZenzaiRow row = rows.get(i);
            items.add(zenzaiItem(i, row.context(), row.reading(), row.target()));
        }
        return new ObjectMapper().writeValueAsString(items);
    }

    /**
     * Builds Zenzai on this machine: writes {@link #zenzaiBuildScript(String)} to {@code work/build.sh} and runs it with
     * {@code bash}. The machine needs Swift 6.4, git, wget, unzip, cmake and ninja. The output is
     * {@code work/build.log}.
     *
     * @param work the work directory
     * @return the exit status of the script
     * @throws IOException          if a file cannot be written
     * @throws InterruptedException if the wait is interrupted
     */
    public static int zenzaiLocalBuild(Path work) throws IOException, InterruptedException {
        Files.createDirectories(work);
        Files.writeString(work.resolve("build.sh"), zenzaiBuildScript(work.toAbsolutePath().toString()),
                StandardCharsets.UTF_8);
        return bash(work, "build.sh");
    }

    /**
     * The {@link ZenzaiHost} of this machine: the package directory is {@code work/pkg}.
     *
     * @param work the work directory of {@link #zenzaiLocalBuild(Path)}
     * @return the host
     */
    public static ZenzaiHost zenzaiLocalHost(Path work) {
        Path pkg = work.resolve("pkg");
        return new ZenzaiHost() {
            @Override
            public void write(String name, String content) throws IOException {
                Files.writeString(pkg.resolve(name), content, StandardCharsets.UTF_8);
            }

            @Override
            public String read(String name) throws IOException {
                return Files.readString(pkg.resolve(name), StandardCharsets.UTF_8);
            }

            @Override
            public ZenzaiResult run(String command) throws IOException, InterruptedException {
                Process process = new ProcessBuilder("bash", "-c", command).directory(pkg.toFile())
                        .redirectErrorStream(true).start();
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                return new ZenzaiResult(process.waitFor(), output);
            }

            @Override
            public void copyOutputs(Path target) throws IOException {
                Files.createDirectories(target);
                try (Stream<Path> files = Files.list(pkg.resolve("out"))) {
                    for (Path file : files.toList()) {
                        Files.copy(file, target.resolve(file.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        };
    }

    /**
     * Runs Zenzai on this machine: copies the input files to {@code work/pkg/in} and runs
     * {@link #zenzaiRunScript(String)} with {@code bash}. The output is {@code work/run.log}; the files
     * {@code work/pkg/out} are collected with {@link #zenzaiCollect}.
     *
     * @param work  the work directory of {@link #zenzaiLocalBuild(Path)}
     * @param inDir the directory of the input files of both benchmarks
     * @return the exit status of the script
     * @throws IOException          if a file cannot be copied or written
     * @throws InterruptedException if the wait is interrupted
     */
    public static int zenzaiLocalRun(Path work, Path inDir) throws IOException, InterruptedException {
        Path in = work.resolve("pkg/in");
        Files.createDirectories(in);
        try (Stream<Path> files = Files.list(inDir)) {
            for (Path file : files.toList()) {
                Files.copy(file, in.resolve(file.getFileName()), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.writeString(work.resolve("run.sh"), zenzaiRunScript(work.toAbsolutePath().toString()),
                StandardCharsets.UTF_8);
        return bash(work, "run.sh");
    }

    /**
     * The outputs of Zenzai of a benchmark by row number. A row without an output (missing, or the empty output of a
     * crashed row) is not in the map.
     *
     * @param outDir    the directory of the output files
     * @param benchmark the benchmark name
     * @return the output of each row that has one
     * @throws IOException if a file cannot be read
     */
    public static Map<Integer, String> zenzaiOutputs(Path outDir, String benchmark) throws IOException {
        Map<Integer, String> outputs = new TreeMap<>();
        ObjectMapper mapper = new ObjectMapper();
        try (Stream<Path> files = Files.list(outDir)) {
            for (Path file : files.filter(p -> p.getFileName().toString().startsWith(benchmark + "-")
                    && p.getFileName().toString().endsWith(".json")).toList()) {
                for (JsonNode item : mapper.readTree(Files.readString(file, StandardCharsets.UTF_8))) {
                    String output = item.path("output").asText("");
                    if (!output.isEmpty()) {
                        outputs.put(item.path("index").asInt(), output);
                    }
                }
            }
        }
        return outputs;
    }

    /**
     * The package directory in a work directory, the working directory of {@code CliTool}.
     *
     * @param work the work directory
     * @return {@code work/pkg}
     */
    public static String zenzaiPackage(String work) {
        return work + "/pkg";
    }

    /**
     * The rows of a benchmark that are converted: the rows of {@code selected.tsv} (source TAB reference) whose
     * reading and reference are not empty, the same rows that {@link ScoreConversionsOp} scores for every system.
     *
     * @param selected the {@code selected.tsv} of the benchmark (as written by {@code evaluate-engine})
     * @return the rows in the order of the file
     * @throws IOException if the file cannot be read
     */
    public static List<ZenzaiRow> zenzaiRows(Path selected) throws IOException {
        List<ZenzaiRow> rows = new ArrayList<>();
        for (String line : Files.readAllLines(selected, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab < 0) {
                continue;
            }
            String source = line.substring(0, tab);
            String target = line.substring(tab + 1);
            int sep = source.lastIndexOf(SOURCE_SEPARATOR);
            String reading = source.substring(sep + 1);
            if (reading.strip().isEmpty() || target.strip().isEmpty()) {
                continue;
            }
            rows.add(new ZenzaiRow(sep < 0 ? "" : source.substring(0, sep), reading, target));
        }
        return rows;
    }

    /**
     * The shell script that passes the files {@code in/*.json} of the package directory one after the other through
     * {@code CliTool evaluate}, writing {@code out/<same name>}. A file that ends abnormally (the Swift runtime
     * stops the library on a few very long readings) gets its name in {@code failed.txt}, and the run goes on; a
     * file that already has an output is skipped, so the script can be started again.
     *
     * @param work the work directory; the package is {@code work/pkg}
     * @return the script
     */
    public static String zenzaiRunScript(String work) {
        return String.join("\n",
                "cd " + zenzaiPackage(work),
                "mkdir -p out log",
                "touch failed.txt",
                "for f in in/*.json; do",
                "  b=$(basename \"$f\")",
                "  if [ -s \"out/$b\" ]; then continue; fi",
                "  " + zenzaiEvaluateCommand("in/$b", "out/$b") + " > \"log/$b.log\" 2>&1"
                        + " || { echo \"$b\" >> failed.txt; rm -f \"out/$b\"; }",
                "done",
                "");
    }

    /**
     * The {@code swift build} command of the recipe.
     *
     * @return the command
     */
    public static String zenzaiSwiftBuildCommand() {
        return "swift build -c release --traits ZenzaiCPU -Xswiftc -strict-concurrency=minimal -Xlinker -L./"
                + " -Xlinker -lggml -Xlinker -lggml-base -Xlinker -lggml-cpu -j " + ZENZAI_BUILD_JOBS;
    }

    /**
     * Writes the hypotheses file of Zenzai in the form of the one of Mozc: a header and one line per row with
     * {@code kana}, {@code ref} (the reference without marks), {@code hyp} (the output; empty for a crashed row) and
     * {@code cer} (the edit distance divided by the length of the reference, in code points).
     *
     * @param rows    the rows of the benchmark
     * @param outputs the outputs by row number
     * @param out     the file to write
     * @throws IOException if the file cannot be written
     */
    public static void zenzaiWriteHypotheses(List<ZenzaiRow> rows, Map<Integer, String> outputs, Path out)
            throws IOException {
        StringBuilder sb = new StringBuilder("kana\tref\thyp\tcer\n");
        for (int i = 0; i < rows.size(); i++) {
            String reference = rows.get(i).target().replace("|", "");
            String hypothesis = outputs.getOrDefault(i, "").replace('\t', ' ').replace('\n', ' ');
            int length = reference.codePointCount(0, reference.length());
            double cer = length == 0 ? 0.0 : (double) Py.editDistance(hypothesis, reference) / length;
            sb.append(rows.get(i).reading().strip()).append('\t').append(reference).append('\t').append(hypothesis)
                    .append('\t').append(String.format("%.6f", cer)).append('\n');
        }
        Files.writeString(out, sb.toString(), StandardCharsets.UTF_8);
    }

    /**
     * Writes the input files of a benchmark, {@link #ZENZAI_FILE_ROWS} rows each.
     *
     * @param selected  the {@code selected.tsv} of the benchmark
     * @param benchmark the benchmark name, {@code test-A} or {@code test-B}
     * @param inDir     the directory to write the files in
     * @return the number of rows
     * @throws IOException if a file cannot be read or written
     */
    public static int zenzaiWriteInputs(Path selected, String benchmark, Path inDir) throws IOException {
        List<ZenzaiRow> rows = zenzaiRows(selected);
        Files.createDirectories(inDir);
        for (int first = 0, file = 0; first < rows.size(); first += ZENZAI_FILE_ROWS, file++) {
            Files.writeString(inDir.resolve(zenzaiFileName(benchmark, file)),
                    zenzaiItems(rows, first, ZENZAI_FILE_ROWS), StandardCharsets.UTF_8);
        }
        return rows.size();
    }

    /**
     * The most tokens that zenz alone may write for a reading: its characters plus {@link #ZENZ_EXTRA_TOKENS}.
     *
     * @param katakana the reading
     * @return the limit ({@code n_predict})
     */
    public static int zenzMaxTokens(String katakana) {
        return katakana.codePointCount(0, katakana.length()) + ZENZ_EXTRA_TOKENS;
    }

    /**
     * Reads the outputs of zenz alone of a benchmark from all its part files.
     *
     * @param outDir    the output directory
     * @param benchmark the benchmark name
     * @param skipped   receives the numbers of the rows that were skipped because they do not fit the context
     * @return the outputs by row number (a skipped row has none)
     * @throws IOException if a file cannot be read
     */
    public static Map<Integer, String> zenzOutputs(Path outDir, String benchmark, List<Integer> skipped)
            throws IOException {
        Map<Integer, String> outputs = new TreeMap<>();
        ObjectMapper mapper = new ObjectMapper();
        if (!Files.isDirectory(outDir)) {
            return outputs;
        }
        try (Stream<Path> files = Files.list(outDir)) {
            for (Path file : files.filter(p -> p.getFileName().toString().startsWith(benchmark + ".shard-")
                    && p.getFileName().toString().endsWith(".jsonl")).sorted().toList()) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) {
                        continue;
                    }
                    JsonNode item = mapper.readTree(line);
                    int row = item.path("row").asInt();
                    if (item.path("skipped").asBoolean(false)) {
                        skipped.add(row);
                    } else {
                        outputs.put(row, item.path("output").asText(""));
                    }
                }
            }
        }
        return outputs;
    }

    /**
     * The prompt of zenz v3 (the order of {@code ZenzPromptBuilder} of AzooKeyKanaKanjiConverter and of
     * {@code bench_zenz.py}): the context mark, the last {@link #ZENZ_CONTEXT_CHARS} characters of the context, the
     * input mark, the reading in katakana and the output mark. The context mark and the context are left out when the
     * context is empty. There is no beginning-of-text token; the server reads the marks as special tokens.
     *
     * @param context the context ({@code context_text}), possibly empty
     * @param katakana the reading in katakana
     * @return the prompt
     */
    public static String zenzPrompt(String context, String katakana) {
        StringBuilder sb = new StringBuilder();
        if (!context.isEmpty()) {
            int count = context.codePointCount(0, context.length());
            int from = count > ZENZ_CONTEXT_CHARS ? context.offsetByCodePoints(0, count - ZENZ_CONTEXT_CHARS) : 0;
            sb.append(ZENZ_CONTEXT_MARK).append(context.substring(from));
        }
        return sb.append(ZENZ_INPUT_MARK).append(katakana).append(ZENZ_OUTPUT_MARK).toString();
    }

    /**
     * The arguments of the {@code llama-server} that runs zenz alone on the CPU (without the program and the
     * {@code nice} in front): the model, a local port, {@link #ZENZ_THREADS} threads, the pre-tokenizer of the
     * gguf set to {@code gpt-2}, the context length of the model, no layers on a GPU and one slot.
     *
     * @param gguf the model file
     * @param port the port on 127.0.0.1
     * @return the arguments
     */
    public static List<String> zenzServerArguments(String gguf, int port) {
        return List.of("-m", gguf, "--port", Integer.toString(port), "--host", "127.0.0.1", "-t",
                Integer.toString(ZENZ_THREADS), "--override-kv", "tokenizer.ggml.pre=str:gpt-2", "-c",
                Integer.toString(ZENZ_CONTEXT_LENGTH), "-ngl", "0", "--parallel", "1", "--no-webui", "--no-warmup");
    }

    /**
     * The file that holds the outputs of one part of the rows of a benchmark: {@code BENCHMARK.shard-N.jsonl}, one
     * JSON object per row ({@code row}, {@code output}, and {@code skipped} true for a row that does not fit the
     * context of the model).
     *
     * @param outDir    the output directory
     * @param benchmark the benchmark name
     * @param shard     the number of the part
     * @return the path
     */
    public static Path zenzShardFile(Path outDir, String benchmark, int shard) {
        return outDir.resolve(benchmark + ".shard-" + shard + ".jsonl");
    }

    /**
     * A sample of FineWeb-2, made by {@code select-pages chunks}. Each sample leaves out the documents and the
     * sentences of all samples before it.
     *
     * @param name             the name of the sample, which is also the name of its directory
     * @param seed             the seed that chooses the row groups and the documents
     * @param firstChunk       the number of the first chunk
     * @param rowGroupsPerFile the row groups read from each parquet file
     * @param targetSentences  the sentences after which the sample stops
     */
    public record Sample(String name, long seed, int firstChunk, int rowGroupsPerFile, long targetSentences) {

        /**
         * Returns the arguments of {@code select-pages} that make this sample.
         *
         * @param outDir  the directory to write the chunks to
         * @param exclude the directory of the earlier samples, or {@code null} for the first sample
         * @return the arguments
         */
        public String[] selectPagesArguments(Path outDir, Path exclude) {
            List<String> args = new ArrayList<>(List.of("chunks", outDir.toString(), "--revision", FINEWEB2_REVISION,
                    "--seed", Long.toString(seed), "--first-chunk", Integer.toString(firstChunk),
                    "--row-groups-per-file", Integer.toString(rowGroupsPerFile),
                    "--target-sentences", Long.toString(targetSentences)));
            if (exclude != null) {
                args.addAll(List.of("--exclude", exclude.toString()));
            }
            return args.toArray(new String[0]);
        }
    }

    /**
     * One row of the benchmark that Zenzai converts.
     *
     * @param context the context of the source, as given to the engine ({@code context_text} of Zenzai)
     * @param reading the reading in hiragana
     * @param target  the reference with bunsetsu marks
     */
    public record ZenzaiRow(String context, String reading, String target) {
    }

    /**
     * The place where Zenzai is built and run, as the check and the collection see it: a package directory (the
     * working directory of {@code CliTool}) on this machine, or on another machine or in a container. Every name is
     * relative to the package directory.
     */
    public interface ZenzaiHost {

        /**
         * Writes a file.
         *
         * @param name    the name of the file
         * @param content the content
         * @throws IOException if the file cannot be written
         * @throws InterruptedException if the call is interrupted
         */
        void write(String name, String content) throws IOException, InterruptedException;

        /**
         * Reads a file.
         *
         * @param name the name of the file
         * @return the content
         * @throws IOException if the file cannot be read
         * @throws InterruptedException if the call is interrupted
         */
        String read(String name) throws IOException, InterruptedException;

        /**
         * Runs a shell command in the package directory.
         *
         * @param command the command
         * @return the exit status and the output of the command
         * @throws IOException if the command cannot be started
         * @throws InterruptedException if the call is interrupted
         */
        ZenzaiResult run(String command) throws IOException, InterruptedException;

        /**
         * Copies the directory {@code out} of the package directory to a directory that does not exist yet.
         *
         * @param target the directory to create
         * @throws IOException if the copy fails
         * @throws InterruptedException if the call is interrupted
         */
        void copyOutputs(Path target) throws IOException, InterruptedException;
    }

    /**
     * The result of a command of a {@link ZenzaiHost}.
     *
     * @param status the exit status
     * @param output the standard output and the standard error
     */
    public record ZenzaiResult(int status, String output) {
    }
}
