package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs;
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
import com.github.oogasawa.slmime.dataprocessing.plan.train.H200TrainingJob;
import com.github.oogasawa.slmime.dataprocessing.plan.train.TrainingSettings;
import com.github.oogasawa.slmime.dataprocessing.plan.train.WeightExporter;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata.ContextDataBuilder;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.SudachiSegmenter;
import com.github.oogasawa.slmime.dataprocessing.prod.engineeval.EngineEvaluation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Strategy 3: the procedure that makes all the chunks of the Japanese Wikipedia again with Gemma 4 (31B) on h200-01,
 * and trains the model {@value #RUN_NAME} on them. The training data is one file, {@code strategy3-train.tsv}, with no
 * dictionary hints; the files of strategy 1 are not used. The plan is the document
 * {@code Strategy3Overview_261220_oo01}.
 *
 * <p>The steps are {@link #step1()} to {@link #step8(WeightFile, SplitContextDataAB)}. The bunsetsu data is
 * made by {@link #step2(PairIntermediateChunks, List)}, which sends chunks to every given server at once.</p>
 */
public final class Strategy3 {

    /**
     * The chat completions URL of the GPU broker of a007, which passes the requests to the vLLM servers. Only a Pod
     * of the namespace {@code kkime-pairs} of a007 can reach it.
     */
    public static final String GPU_BROKER_URL = "http://gpu-broker.gpu-broker.svc:28005/v1/chat/completions";

    /** The name that the vLLM server of h200-01 serves Gemma 4 (31B) under. */
    public static final String GEMMA_MODEL = "gemma4-31b";

    /** The number of chunks sent to Gemma 4 (31B) at a time: the server runs 32 sequences at once. */
    public static final int PAIR_MAKERS = 32;

    /** The server that {@link #run(Path, Path, Path, List)} uses when none is given. */
    public static final MakePairs.Endpoint DEFAULT_ENDPOINT =
            new MakePairs.Endpoint(GPU_BROKER_URL, GEMMA_MODEL, PAIR_MAKERS);

    /** The number of threads of {@code clean-readings}, few enough not to take all the cores of the computer. */
    public static final int CLEAN_READINGS_WORKERS = 8;

    /**
     * The characters of context in the context data; the weight file of the model carries it to the engine.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int CONTEXT_CHARS = 100;

    /** The number of {@code conversion-dump} processes of step 8, few enough not to take all the cores. */
    public static final int EVALUATION_PROCESSES = 8;

    /** The name of the model of strategy 3. */
    public static final String RUN_NAME = "strategy3-v2";

    /**
     * The training job of {@link #RUN_NAME} on b200-04: 2 GPUs, with the settings shared with strategy 2. The
     * 1,024 rows of a step are shared by the 2 GPUs, so the steps are those of 4 GPUs. The memory is 500G: the 4
     * GPUs of strategy2-v2 (90.3 million rows) used at most 741 GB, and this run has 2 processes and 28.7 million
     * rows; with 500G the job fits beside the jobs of other users on b200-04.
     */
    public static final B200TrainingJob TRAINING_JOB =
            new B200TrainingJob(RUN_NAME, 2, "500G", "3-00:00:00", TrainingSettings.SHARED);

    /**
     * The training job of {@link #RUN_NAME} on GPUs 0 to 3 of h200-01, with the same settings as
     * {@link #TRAINING_JOB}: the 1,024 rows of a step are shared by the 4 GPUs, so the steps are the same. It writes
     * the same checkpoints, so step 7 reads them as it reads those of {@link #TRAINING_JOB}.
     */
    public static final H200TrainingJob H200_TRAINING_JOB =
            new H200TrainingJob(RUN_NAME, List.of(0, 1, 2, 3), TrainingSettings.SHARED);

    /** The name of the model of strategy 3 trained with dictionary hints, for the engine of version 4 (2.5). */
    public static final String HINT_RUN_NAME = "strategy3-v4";

    /**
     * The training job of {@link #HINT_RUN_NAME} on GPUs 0 to 3 of h200-01: the settings of
     * {@link #H200_TRAINING_JOB}, the hint data of {@link #hintData(Path)}.
     */
    public static final H200TrainingJob H200_HINT_TRAINING_JOB =
            new H200TrainingJob(HINT_RUN_NAME, List.of(0, 1, 2, 3), TrainingSettings.SHARED);

    /** The number of threads that make hints; h200-01 has 128 CPUs. */
    public static final int HINT_WORKERS = 24;

    /** The name of a chunk file of the hiragana-kanji pair intermediate data. */
    private static final Pattern CHUNK_NAME = Pattern.compile("wiki_(\\d{7})\\.tsv");

    /** The name of a chunk of the bunsetsu data and the dictionary-fixed bunsetsu data of strategy 3. */
    private static final Pattern BUNSETSU_CHUNK_NAME = Pattern.compile("strategy3-wiki_(\\d{7})_pairs\\.tsv");

    /** The logger of strategy 3. */
    private static final Logger logger = Logger.getLogger(Strategy3.class.getName());

    /** The names and places of the data sets of Wikipedia. */
    private final WikipediaDataLayout wiki;

    /** The places of the benchmark test data that step 8 reads: the context data of test-A and test-B. */
    private final Strategy2DataLayout benchmarks;

    /** The dictionaries that step 3 uses; null where only the steps that need none are run. */
    private final ReadingDictionaries dictionaries;

    /**
     * Creates strategy 3 that keeps its data sets under a root.
     *
     * @param root         the directory that has {@code wikipedia/} in it
     * @param dictionaries the dictionaries that step 3 uses
     */
    public Strategy3(Path root, ReadingDictionaries dictionaries) {
        this.wiki = new WikipediaDataLayout(root);
        this.benchmarks = new Strategy2DataLayout(root);
        this.dictionaries = dictionaries;
    }

    /**
     * Returns the chunks of the bunsetsu data in {@code ROOT/wikipedia/3-bunsetsu/}, named
     * {@code strategy3-wiki_NNNNNNN_pairs.tsv}.
     *
     * @return the chunks in the order of their names
     * @throws IOException if the directory cannot be read
     */
    List<Path> bunsetsuChunks() throws IOException {
        return chunksIn(wiki.bunsetsu.dir);
    }

    /**
     * Returns the number in the name of a chunk of strategy 3.
     *
     * @param chunk a file of the form that {@code CHUNK_NAME} matches
     * @return the number of the chunk
     * @throws IllegalArgumentException if the file name has another form
     */
    private static int chunkNumber(Path chunk) {
        Matcher matcher = CHUNK_NAME.matcher(chunk.getFileName().toString());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not a chunk file: " + chunk);
        }
        return Integer.parseInt(matcher.group(1));
    }

    /**
     * Returns the files of a directory named {@code strategy3-wiki_NNNNNNN_pairs.tsv}.
     *
     * @param dir the directory
     * @return the chunks in the order of their names
     * @throws IOException if the directory cannot be read
     */
    List<Path> chunksIn(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> BUNSETSU_CHUNK_NAME.matcher(p.getFileName().toString()).matches()).sorted()
                    .toList();
        }
    }

    /**
     * Returns the places of the context data of strategy 3: its own training and training-loss files, and the context
     * data of test-A and test-B.
     *
     * @return the context data, which need not exist yet
     */
    SplitContextDataAB contextFiles() {
        return new SplitContextDataAB(wiki.context.file(Strategy.STRATEGY3, Purpose.TRAIN),
                wiki.context.file(Strategy.STRATEGY3, Purpose.VALID), benchmarks.contextTestA(),
                benchmarks.contextTestB());
    }

    /**
     * Returns the purpose of a chunk of the dictionary-fixed bunsetsu data in strategy 3: {@link Purpose#EVAL} for a
     * chunk of test-A, {@link Purpose#VALID} when the CRC32 of {@code wiki_NNNNNNN_pairs.tsv} modulo 100 is 0, and
     * {@link Purpose#TRAIN} otherwise.
     *
     * @param chunk           a chunk named {@code strategy3-wiki_NNNNNNN_pairs.tsv}
     * @param benchmarkChunks the chunks of test-A, as {@code wiki_NNNNNNN.tsv}
     * @return the purpose of the chunk
     * @throws IllegalArgumentException if the file name is not the name of a chunk of strategy 3
     */
    static Purpose purposeOf(Path chunk, Set<String> benchmarkChunks) {
        Matcher matcher = BUNSETSU_CHUNK_NAME.matcher(chunk.getFileName().toString());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not a chunk of strategy 3: " + chunk);
        }
        if (benchmarkChunks.contains("wiki_" + matcher.group(1) + ".tsv")) {
            return Purpose.EVAL;
        }
        String name = "wiki_" + matcher.group(1) + "_pairs.tsv";
        return ContextDataBuilder.splitOf(name, 1, 0).equals("valid") ? Purpose.VALID : Purpose.TRAIN;
    }

    /**
     * Runs the steps of strategy 3 in order with the data sets under the default root
     * {@link WikipediaDataLayout#DEFAULT_ROOT}, the benchmark test data of strategy 2 and {@link #DEFAULT_ENDPOINT}.
     *
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if a step is interrupted
     */
    public static void run() throws IOException, InterruptedException {
        Strategy2DataLayout layout = new Strategy2DataLayout(WikipediaDataLayout.DEFAULT_ROOT);
        run(WikipediaDataLayout.DEFAULT_ROOT, layout.dictFixedBunsetsuTestA(), layout.dictFixedBunsetsuTestB(),
                List.of(DEFAULT_ENDPOINT));
    }

    /**
     * Runs the steps of strategy 3 in order, from {@link #step1()} to {@link #step8(WeightFile,
     * SplitContextDataAB)}. The dictionaries that are not there yet are downloaded first.
     *
     * @param root      the root directory, such as {@code ~/tmp/strategy3-small} for a test
     * @param testA     the benchmark test data of Wikipedia, test-A
     * @param testB     the benchmark test data of FineWeb-2, test-B
     * @param endpoints the servers that write the bunsetsu data
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if a step is interrupted
     */
    public static void run(Path root, Path testA, Path testB, List<MakePairs.Endpoint> endpoints)
            throws IOException, InterruptedException {
        Strategy3 strategy3 = new Strategy3(root, new DictionaryLayout(root).ensureReadingDictionaries());
        PairIntermediateChunks all = strategy3.step1();
        BunsetsuChunks bunsetsu = strategy3.step2(all, endpoints);
        DictFixedBunsetsuChunks fixed = strategy3.step3(bunsetsu);
        SplitDictFixedBunsetsuAB split = strategy3.step4(fixed, testA, testB);
        SplitContextDataAB context = strategy3.step5(split);
        Checkpoint checkpoint = strategy3.step6(context);
        WeightFile weights = strategy3.step7(checkpoint);
        strategy3.step8(weights, context);
    }

    /**
     * Runs steps 4 and 5 on the dictionary-fixed bunsetsu data that step 3 already made, all the chunks in
     * {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/}.
     *
     * @param root  the root directory
     * @param testA the benchmark test data of Wikipedia, test-A
     * @param testB the benchmark test data of FineWeb-2, test-B
     * @return the context data
     * @throws IOException if a file cannot be read or written
     */
    public static SplitContextDataAB runData(Path root, Path testA, Path testB) throws IOException {
        Strategy3 strategy3 = new Strategy3(root, null);
        DictFixedBunsetsuChunks fixed = new DictFixedBunsetsuChunks(strategy3.chunksIn(strategy3.wiki.dictFixedBunsetsu.dir));
        return strategy3.step5(strategy3.step4(fixed, testA, testB));
    }

    /**
     * Runs step 3 on the bunsetsu data that step 2 already made: the chunks {@code strategy3-wiki_NNNNNNN_pairs.tsv}
     * in {@code ROOT/wikipedia/3-bunsetsu/}. The dictionaries that are not there yet are downloaded first.
     *
     * @param root the root directory
     * @return the dictionary-fixed bunsetsu data
     * @throws IOException          if a file cannot be read or written
     * @throws InterruptedException if the download is interrupted
     */
    public static DictFixedBunsetsuChunks runDict(Path root) throws IOException, InterruptedException {
        Strategy3 strategy3 = new Strategy3(root, new DictionaryLayout(root).ensureReadingDictionaries());
        return strategy3.step3(new BunsetsuChunks(strategy3.bunsetsuChunks()));
    }

    /**
     * Runs steps 7 and 8 on the checkpoint that step 6 wrote, {@link #TRAINING_JOB}'s {@code best.pt}: exports the
     * weights and measures the accuracy on test-A and test-B.
     *
     * @param root the root directory
     * @return the table of the accuracy, {@code ROOT/evaluation/metrics-strategy3.tsv}
     * @throws IOException          if a file cannot be read or written
     * @throws InterruptedException if the export or the evaluation is interrupted
     */
    public static AccuracyTable runEvaluate(Path root) throws IOException, InterruptedException {
        Strategy3 strategy3 = new Strategy3(root, null);
        WeightFile weights = strategy3.step7(TRAINING_JOB.bestCheckpoint());
        return strategy3.step8(weights, strategy3.contextFiles());
    }

    /**
     * Runs steps 1 and 2: makes the bunsetsu data of all the chunks under {@code ROOT/wikipedia/}.
     *
     * @param root      the root directory
     * @param endpoints the servers that write the bunsetsu data
     * @return the bunsetsu data of all the chunks
     * @throws IOException if a chunk cannot be listed or its bunsetsu data is missing at the end
     */
    public static BunsetsuChunks runPairs(Path root, List<MakePairs.Endpoint> endpoints) throws IOException {
        Strategy3 strategy3 = new Strategy3(root, null);
        return strategy3.step2(strategy3.step1(), endpoints);
    }

    /**
     * Runs step 6 on the context data that step 5 already made.
     *
     * @param root the root directory
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the job cannot be submitted or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public static Checkpoint runTrain(Path root) throws IOException, InterruptedException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        return TRAINING_JOB.submitAndWait(wiki.context.file(Strategy.STRATEGY3, Purpose.TRAIN),
                wiki.context.file(Strategy.STRATEGY3, Purpose.VALID));
    }

    /**
     * Runs step 6 on h200-01 with {@link #H200_TRAINING_JOB}, on the context data that step 5 already made. This must
     * be run on h200-01.
     *
     * @param root the root directory
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the job cannot be started or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public static Checkpoint runTrainH200(Path root) throws IOException, InterruptedException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        return H200_TRAINING_JOB.runAndWait(wiki.context.file(Strategy.STRATEGY3, Purpose.TRAIN),
                wiki.context.file(Strategy.STRATEGY3, Purpose.VALID));
    }

    /**
     * Puts dictionary hints in the context data of step 5, as {@link Strategy1Hint#hintData(Path)} does for
     * {@code strategy1-v4}: the same dictionary, limits and share of wrong hints. The files written are
     * {@code ROOT/wikipedia/6-hint/strategy3-train.tsv} and {@code strategy3-valid.tsv}; the input files are not changed.
     *
     * @param root the root directory
     * @return the numbers of rows written, in the order training, training-loss
     * @throws IOException if a file cannot be read or written
     */
    public static List<HintRows.Counts> hintData(Path root) throws IOException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        HintRows rows = HintRows.answerAware(
                HintRows.loadHardWords(new DictionaryLayout(root).hardWords(), Strategy1Hint.FEWEST_CHARS),
                Strategy1Hint.SHORTEST, Strategy1Hint.MOST, Strategy1Hint.MAX_LEN, Strategy1Hint.WRONG_PERCENT);
        Files.createDirectories(wiki.hint.dir);
        List<HintRows.Counts> counts = new ArrayList<>();
        for (Purpose purpose : List.of(Purpose.TRAIN, Purpose.VALID)) {
            counts.add(rows.convertFile(wiki.context.file(Strategy.STRATEGY3, purpose),
                    wiki.hint.file(Strategy.STRATEGY3, purpose), true, HINT_WORKERS));
        }
        return counts;
    }

    /**
     * Trains {@value #HINT_RUN_NAME} on GPUs 0 to 3 of h200-01 with {@link #H200_HINT_TRAINING_JOB}, on the hint data
     * of {@link #hintData(Path)}. The character table is that of {@value #RUN_NAME}, copied into the data directory of
     * the run before the first start, so that both models read the same characters; a hint word with a character
     * the table lacks is read as unknown. This must be run on h200-01. A run that was stopped is resumed by running
     * this again.
     *
     * @param root the root directory
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the character table of {@value #RUN_NAME} is missing, or the job fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public static Checkpoint runTrainHintH200(Path root) throws IOException, InterruptedException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        Path dataDir = Files.createDirectories(
                B200TrainingJob.TRAIN_HOME.resolve("data").resolve(HINT_RUN_NAME));
        Path tokenizer = dataDir.resolve("tokenizer.json");
        if (!Files.exists(tokenizer)) {
            Files.copy(B200TrainingJob.TRAIN_HOME.resolve("data").resolve(RUN_NAME).resolve("tokenizer.json"),
                    tokenizer);
        }
        return H200_HINT_TRAINING_JOB.runAndWait(wiki.hint.file(Strategy.STRATEGY3, Purpose.TRAIN),
                wiki.hint.file(Strategy.STRATEGY3, Purpose.VALID));
    }

    /**
     * Step 1: lists all the chunks of the hiragana-kanji pair intermediate data, {@code wiki_NNNNNNN.tsv} in
     * {@code ROOT/wikipedia/2-pair-intermediate/}, in the order of their names. There is no choice of a part of
     * them: strategy 3 makes all of them.
     *
     * @return all the chunks
     * @throws IOException if the directory cannot be read, or has no chunk
     */
    public PairIntermediateChunks step1() throws IOException {
        List<Path> chunks;
        try (Stream<Path> files = Files.list(wiki.pairIntermediate.dir)) {
            chunks = files.filter(p -> CHUNK_NAME.matcher(p.getFileName().toString()).matches()).sorted().toList();
        }
        if (chunks.isEmpty()) {
            throw new IOException("Step 1 found no chunk wiki_NNNNNNN.tsv in " + wiki.pairIntermediate.dir);
        }
        logger.info("Step 1 found " + chunks.size() + " chunks in " + wiki.pairIntermediate.dir);
        return new PairIntermediateChunks(chunks);
    }

    /**
     * Step 2: has Gemma 4 (31B) write the bunsetsu data of every chunk, {@code strategy3-wiki_NNNNNNN_pairs.tsv} in
     * {@code ROOT/wikipedia/3-bunsetsu/}, with {@link MakePairs#make(List, List, java.util.function.Function)}. A
     * chunk whose bunsetsu data is there is not made again, so the step can be run again after a failure.
     *
     * @param chunks    the chunks, from {@link #step1()}
     * @param endpoints the servers, with the number of chunks sent to each at a time
     * @return the bunsetsu data of all the chunks
     * @throws IOException if the bunsetsu data of a chunk is missing at the end; run the step again to make it
     */
    public BunsetsuChunks step2(PairIntermediateChunks chunks, List<MakePairs.Endpoint> endpoints)
            throws IOException {
        Files.createDirectories(wiki.bunsetsu.dir);
        MakePairs.make(endpoints, chunks.chunks(), chunk -> wiki.bunsetsu.chunk(Strategy.STRATEGY3, chunkNumber(chunk)));
        List<Path> bunsetsu = new ArrayList<>();
        int missing = 0;
        for (Path chunk : chunks.chunks()) {
            Path file = wiki.bunsetsu.chunk(Strategy.STRATEGY3, chunkNumber(chunk));
            if (Files.exists(file)) {
                bunsetsu.add(file);
            } else {
                missing++;
            }
        }
        if (missing > 0) {
            throw new IOException("Step 2 did not make the bunsetsu data of " + missing + " of "
                    + chunks.chunks().size() + " chunks; run step 2 again to make them");
        }
        logger.info("Step 2 made the bunsetsu data of " + bunsetsu.size() + " chunks in " + wiki.bunsetsu.dir);
        return new BunsetsuChunks(List.copyOf(bunsetsu));
    }

    /**
     * Step 3: fixes the readings of the bunsetsu data with the dictionaries, {@code clean-readings}, into
     * {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/}.
     *
     * @param bunsetsu the bunsetsu data, from {@link #step2(PairIntermediateChunks, List)}
     * @return the dictionary-fixed bunsetsu data, one file for each chunk, with the name of the chunk
     * @throws IOException if a file cannot be read or written
     */
    public DictFixedBunsetsuChunks step3(BunsetsuChunks bunsetsu) throws IOException {
        try (SudachiSegmenter.Loaded sudachi = new SudachiSegmenter.Loaded(dictionaries.sudachiDict())) {
            CleanReadingsOp.execute(bunsetsu.chunks(), wiki.dictFixedBunsetsu.dir,
                    wiki.dictFixedBunsetsu.changes(Strategy.STRATEGY3), dictionaries.kanjidic(),
                    dictionaries.jmdict(), CLEAN_READINGS_WORKERS, 0, sudachi::newSegmenter, System.out);
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Step 3 failed", e);
        }
        List<Path> fixed = new ArrayList<>();
        for (Path file : bunsetsu.chunks()) {
            fixed.add(wiki.dictFixedBunsetsu.dir.resolve(file.getFileName()));
        }
        return new DictFixedBunsetsuChunks(List.copyOf(fixed));
    }

    /**
     * Step 4: splits the dictionary-fixed bunsetsu data into one training file and one training-loss file,
     * {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy3-train.tsv} and {@code strategy3-valid.tsv}: the heading
     * line and then the rows of the chunks, in the order of the chunk names. The benchmark test data are test-A and
     * test-B, which are fixed and not made here.
     *
     * <p>The chunks of test-A (the {@code source} column of its rows) are left out by name. Of the other chunks,
     * those whose name {@code wiki_NNNNNNN_pairs.tsv} has a CRC32 of 0 modulo 100 are the training-loss data, the rest
     * are the training data (the rule of strategy 2). The rows whose sentence is a sentence of test-A or test-B are
     * removed from both, so that a benchmark sentence is never learned.</p>
     *
     * @param fixed the dictionary-fixed bunsetsu data, from {@link #step3(BunsetsuChunks)}
     * @param testA the benchmark test data of Wikipedia, test-A
     * @param testB the benchmark test data of FineWeb-2, test-B
     * @return the training data, the training-loss data, test-A and test-B
     * @throws IOException if a file cannot be read or written
     */
    public SplitDictFixedBunsetsuAB step4(DictFixedBunsetsuChunks fixed, Path testA, Path testB) throws IOException {
        BunsetsuRows.logIfSame(testA, WikipediaDataLayout.TEST_A, WikipediaDataLayout.TEST_A_SHA256);
        BunsetsuRows.logIfSame(testB, WikipediaDataLayout.TEST_B, WikipediaDataLayout.TEST_B_SHA256);
        Set<String> benchmarkChunks = Strategy2.chunksOf(testA);
        Set<String> benchmarkSentences = BunsetsuRows.sentencesOf(testA);
        benchmarkSentences.addAll(BunsetsuRows.sentencesOf(testB));
        ChunksByPurpose chunks = ChunksByPurpose.of(fixed.chunks(), chunk -> purposeOf(chunk, benchmarkChunks));
        logger.info("Step 4: " + chunks.training().size() + " training chunks, " + chunks.trainingLoss().size()
                + " training-loss chunks, " + chunks.benchmarkTest().size() + " chunks of test-A left out");
        SplitDictFixedBunsetsuAB split = new SplitDictFixedBunsetsuAB(
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY3, Purpose.TRAIN),
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY3, Purpose.VALID), testA, testB);
        Files.createDirectories(split.training().getParent());
        BunsetsuRows.concatenate(chunks.training(), split.training(), benchmarkSentences);
        BunsetsuRows.concatenate(chunks.trainingLoss(), split.trainingLoss(), benchmarkSentences);
        return split;
    }

    /**
     * Step 5: makes the context data of the training data and the training-loss data, with no dictionary hints, into
     * {@code ROOT/wikipedia/5-context/strategy3-train.tsv} and {@code strategy3-valid.tsv}. The context data of
     * test-A and test-B are the ones that strategies 1 and 2 made, {@link Strategy2DataLayout#contextTestA()} and
     * {@link Strategy2DataLayout#contextTestB()}: they are not made again. The options are those of strategy 2,
     * {@link Strategy2#contextOptions()}.
     *
     * @param split the dictionary-fixed bunsetsu data, from {@link #step4(DictFixedBunsetsuChunks, Path, Path)}
     * @return the context data
     * @throws IOException if a file cannot be read or written
     */
    public SplitContextDataAB step5(SplitDictFixedBunsetsuAB split) throws IOException {
        SplitContextDataAB context = contextFiles();
        Files.createDirectories(wiki.context.dir);
        ContextDataBuilder.Options options = Strategy2.contextOptions();
        ContextDataBuilder.buildSplit(split.training(), "train", context.training(), options, System.out);
        ContextDataBuilder.buildSplit(split.trainingLoss(), "valid", context.trainingLoss(), options, System.out);
        return context;
    }

    /**
     * Step 6: trains the model {@value #RUN_NAME} on B200 with {@link #TRAINING_JOB}, and waits until it ends. This
     * must be run on at022vm02, where {@code sbatch} submits to the B200 nodes.
     *
     * @param context the context data, from {@link #step5(SplitDictFixedBunsetsuAB)}
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the job cannot be submitted or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public Checkpoint step6(SplitContextDataAB context) throws IOException, InterruptedException {
        return TRAINING_JOB.submitAndWait(context.training(), context.trainingLoss());
    }

    /**
     * Step 7: converts the checkpoint into the weight file that SLM-IME reads.
     *
     * @param checkpoint the checkpoint, from {@link #step6(SplitContextDataAB)}
     * @return the weight file
     * @throws IOException          if the weights cannot be exported
     * @throws InterruptedException if the export is interrupted
     */
    public WeightFile step7(Checkpoint checkpoint) throws IOException, InterruptedException {
        return WeightExporter.export(TRAINING_JOB, checkpoint, CONTEXT_CHARS);
    }

    /**
     * Step 8: measures the conversion accuracy on test-A and test-B and compares it with Mozc and Anthy.
     *
     * @param weights the weight file, from {@link #step7(Checkpoint)}
     * @param context the context data, from {@link #step5(SplitDictFixedBunsetsuAB)}; its benchmark test data are used
     * @return the table of the accuracy, {@code ROOT/evaluation/metrics-strategy3.tsv}
     * @throws IOException          if a file cannot be read or written
     * @throws InterruptedException if the evaluation is interrupted
     */
    public AccuracyTable step8(WeightFile weights, SplitContextDataAB context)
            throws IOException, InterruptedException {
        Path evaluation = wiki.dir.getParent().resolve("evaluation");
        EngineEvaluation evaluate = new EngineEvaluation(evaluation, evaluation.resolve("bin/conversion-dump"),
                EVALUATION_PROCESSES);
        Map<String, Path> sources = new LinkedHashMap<>();
        sources.put("test-A", context.benchmarkTestA());
        sources.put("test-B", context.benchmarkTestB());
        List<Path> tables = new ArrayList<>();
        for (Map.Entry<String, Path> benchmark : sources.entrySet()) {
            Path source = benchmark.getValue();
            tables.add(evaluate.evaluateEngine(RUN_NAME, weights.file(), weights.tokenizer(), benchmark.getKey(),
                    source, 0, -1));
            tables.add(evaluate.evaluateExternal("mozc", benchmark.getKey(), source, 0, -1));
            tables.add(evaluate.evaluateExternal("anthy", benchmark.getKey(), source, 0, -1));
        }
        Path metrics = evaluation.resolve("metrics-strategy3.tsv");
        EngineEvaluation.combine(tables, metrics);
        return new AccuracyTable(metrics);
    }
}
