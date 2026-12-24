package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor;
import com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.AccuracyTable;
import com.github.oogasawa.slmime.dataprocessing.plan.data.BunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.ChunksByPurpose;
import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import com.github.oogasawa.slmime.dataprocessing.plan.data.DictFixedBunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs;
import com.github.oogasawa.slmime.dataprocessing.plan.data.PairIntermediateChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.ReadingDictionaries;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitDictFixedBunsetsu;
import com.github.oogasawa.slmime.dataprocessing.plan.data.WeightFile;
import com.github.oogasawa.slmime.dataprocessing.plan.data.WikipediaDump;
import com.github.oogasawa.slmime.dataprocessing.plan.ops.BunsetsuRows;
import com.github.oogasawa.slmime.dataprocessing.plan.train.B200TrainingJob;
import com.github.oogasawa.slmime.dataprocessing.plan.train.TrainingSettings;
import com.github.oogasawa.slmime.dataprocessing.plan.train.WeightExporter;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.ScoreConversionsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.SplitEvalOp;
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

/**
 * Strategy 1: the procedure that makes the first model, to be taken into Debian's official packages as early as
 * possible.
 *
 * <p>The model learns from 1/5 of the whole Japanese Wikipedia. FineWeb-2 is not used because of license concerns.
 * The methods {@link #step1()} to {@link #step10(WeightFile, SplitContextData)} are the steps of the document
 * on the work procedure of strategy 1 ({@code Strategy1Overview_261219_oo01}), in its order.</p>
 */
public final class Strategy1 {

    /** The number of paragraphs in one chunk of the hiragana-kanji pair intermediate data. */
    public static final int PARAGRAPHS_PER_CHUNK = 200;

    /** The chat completions URL of the GPU broker, which passes the requests to the vLLM servers of Gemma 4. */
    public static final String GPU_BROKER_URL = "http://192.168.5.21:30805/v1/chat/completions";

    /** The model that writes the bunsetsu data. */
    public static final String GEMMA_MODEL = "google/gemma-4-26B-A4B-it";

    /** The number of chunks sent to Gemma 4 at a time; the earlier Job ran 7 Pods of 20 workers. */
    public static final int PAIR_MAKERS = 140;

    /** The number of threads of {@code clean-readings}, few enough not to take all the cores of the computer. */
    public static final int CLEAN_READINGS_WORKERS = 8;

    /**
     * The characters of context in the context data; the weight file of the model carries it to the engine.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int CONTEXT_CHARS = 100;

    /**
     * The number of {@code conversion-dump} processes of step 10. It is 1, as Mozc and Anthy convert the sentences
     * one after another in one process, so that the times of the three systems are measured in the same way.
     */
    public static final int EVALUATION_PROCESSES = 1;

    /** The name of the model of strategy 1. */
    public static final String RUN_NAME = "strategy1-v2";

    /**
     * The training job of {@link #RUN_NAME}: one GPU, with the settings shared with strategy 2. The earlier training
     * of 58,758,893 rows on one GPU had a MaxRSS of 556 GB; strategy 1 has 4,776,020 rows.
     */
    public static final B200TrainingJob TRAINING_JOB =
            new B200TrainingJob(RUN_NAME, 1, "400G", "1-00:00:00", TrainingSettings.SHARED);

    /** The name of a chunk file of the hiragana-kanji pair intermediate data. */
    private static final Pattern CHUNK_NAME = Pattern.compile("wiki_(\\d{7})\\.tsv");

    /** The name of a chunk of the bunsetsu data and the dictionary-fixed bunsetsu data of strategy 1. */
    private static final Pattern BUNSETSU_CHUNK_NAME = Pattern.compile("strategy1-wiki_(\\d{7})_pairs\\.tsv");

    /** The logger of strategy 1. */
    private static final Logger logger = Logger.getLogger(Strategy1.class.getName());

    /** The names and places of the data sets of Wikipedia. */
    private final WikipediaDataLayout wiki;

    /** The dictionaries that step 5 uses. */
    private final ReadingDictionaries dictionaries;

    /**
     * Creates strategy 1 that keeps its data sets in the places given by {@code wiki}.
     *
     * @param wiki         the names and places of the data sets of Wikipedia
     * @param dictionaries the dictionaries that step 5 uses
     */
    public Strategy1(WikipediaDataLayout wiki, ReadingDictionaries dictionaries) {
        this.wiki = wiki;
        this.dictionaries = dictionaries;
    }

    /**
     * Returns the number of a chunk from its file name.
     *
     * @param chunk a chunk file, such as {@code ROOT/wikipedia/2-pair-intermediate/wiki_0000010.tsv}
     * @return the number of the chunk, such as 10
     * @throws IllegalArgumentException if the file name is not {@code wiki_<7 digits>.tsv}
     */
    private static int chunkNumber(Path chunk) {
        Matcher matcher = CHUNK_NAME.matcher(chunk.getFileName().toString());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not a chunk file: " + chunk);
        }
        return Integer.parseInt(matcher.group(1));
    }

    /**
     * Returns the purpose of a chunk of the dictionary-fixed bunsetsu data: the CRC32 of {@code wiki_NNNNNNN_pairs.tsv}
     * modulo 100 is 0 for {@link Purpose#VALID}, 1 for {@link Purpose#EVAL} and the rest for {@link Purpose#TRAIN}.
     *
     * @param chunk a chunk named {@code strategy1-wiki_NNNNNNN_pairs.tsv}
     * @return the purpose of the chunk
     * @throws IllegalArgumentException if the file name is not {@code strategy1-wiki_<7 digits>_pairs.tsv}
     */
    static Purpose purposeOf(Path chunk) {
        Matcher matcher = BUNSETSU_CHUNK_NAME.matcher(chunk.getFileName().toString());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Not a chunk of strategy 1: " + chunk);
        }
        return switch (SplitEvalOp.splitOf("wiki_" + matcher.group(1) + "_pairs.tsv", 1, 1)) {
            case "valid" -> Purpose.VALID;
            case "test" -> Purpose.EVAL;
            default -> Purpose.TRAIN;
        };
    }

    /**
     * Runs the steps of strategy 1 in order, from {@link #step1()} to {@link #step10(WeightFile,
     * SplitContextData)}, with the data sets and the dictionaries under the default root
     * {@link WikipediaDataLayout#DEFAULT_ROOT}.
     *
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if a step is interrupted
     */
    public static void run() throws IOException, InterruptedException {
        run(WikipediaDataLayout.DEFAULT_ROOT);
    }

    /**
     * Runs the steps of strategy 1 in order, from {@link #step1()} to {@link #step10(WeightFile,
     * SplitContextData)}, with the data sets under {@code ROOT/wikipedia/} and the dictionaries under
     * {@code ROOT/dictionaries/}. The dictionaries that are not there yet are downloaded first.
     *
     * <p>Step 10 needs the context data of test-B, which only step 7 of strategy 2 makes. It is checked before
     * anything else is done, so that a missing file does not show up after the steps that take days.</p>
     *
     * @param root the root directory, such as {@code ~/tmp/strategy1} for a test
     * @throws IOException          if a step fails to read or write its data, or the context data of test-B is missing
     * @throws InterruptedException if a step is interrupted
     */
    public static void run(Path root) throws IOException, InterruptedException {
        requireTestB(root);
        Strategy1 strategy1 = new Strategy1(new WikipediaDataLayout(root),
                new DictionaryLayout(root).ensureReadingDictionaries());
        WikipediaDump dump = strategy1.step1();
        PairIntermediateChunks all = strategy1.step2(dump);
        PairIntermediateChunks oneFifth = strategy1.step3(all);
        BunsetsuChunks bunsetsu = strategy1.step4(oneFifth);
        DictFixedBunsetsuChunks fixed = strategy1.step5(bunsetsu);
        SplitDictFixedBunsetsu split = strategy1.step6(fixed);
        SplitContextData context = strategy1.step7(split);
        Checkpoint checkpoint = strategy1.step8(context);
        WeightFile weights = strategy1.step9(checkpoint);
        strategy1.step10(weights, context);
    }

    /**
     * Fails if the context data of test-B, which step 10 uses, is not there.
     *
     * @param root the root directory
     * @throws IOException if {@code ROOT/fineweb2/5-context/strategy2-eval.tsv} is not a file
     */
    static void requireTestB(Path root) throws IOException {
        Path testB = new Strategy2DataLayout(root).contextTestB();
        if (!Files.isRegularFile(testB)) {
            throw new IOException("The context data of test-B is missing: " + testB
                    + ". Step 10 uses it, and only step 7 of strategy 2 makes it, from the chunks of step 2 of"
                    + " strategy 1."
                    + " Copy it from a root where strategy 2 was run, or call steps 1 to 9 one by one, then strategy 2"
                    + " to its step 7, then step 10.");
        }
    }

    /**
     * Step 1: makes sure that the XML dump file of the Japanese Wikipedia is at
     * {@code ROOT/wikipedia/1-original/all.xml.bz2}, and downloads it only if the file is not there.
     *
     * <p>The dump, where it is downloaded from and how it is checked are described in {@link WikipediaDump}.</p>
     *
     * @return the dump file
     * @throws IOException          if the download fails, the server does not answer 200, or the md5 of the
     *                              downloaded file is wrong
     * @throws InterruptedException if the download is interrupted
     */
    public WikipediaDump step1() throws IOException, InterruptedException {
        return WikipediaDump.ensureAt(wiki.original.allXmlBz2());
    }

    /**
     * Step 10: measures the conversion accuracy of the C++ engine with the weight file on the benchmark test data
     * test-A and test-B, and of Mozc and Anthy on the same rows, and writes the metrics table
     * {@code ROOT/evaluation/metrics.tsv} (the columns are those of {@link ScoreConversionsOp}). This must be run
     * where the engine program {@code ROOT/evaluation/bin/conversion-dump}, the weight file and both test files
     * are, and where Mozc and Anthy run (192.168.5.13). The files of the run are in {@code ROOT/evaluation/}.
     *
     * @param weights the weight file made by {@link #step9(Checkpoint)}
     * @param context the context data made by {@link #step7(SplitDictFixedBunsetsu)}; its benchmark test data is
     *                test-A
     * @return the table of the accuracy
     * @throws IOException          if a file cannot be read or written, or a conversion fails
     * @throws InterruptedException if the wait for the engine is interrupted
     */
    public AccuracyTable step10(WeightFile weights, SplitContextData context)
            throws IOException, InterruptedException {
        Path root = wiki.dir.getParent();
        Path evaluation = root.resolve("evaluation");
        EngineEvaluation evaluate = new EngineEvaluation(evaluation, evaluation.resolve("bin/conversion-dump"),
                EVALUATION_PROCESSES);
        Map<String, Path> benchmarks = new LinkedHashMap<>();
        benchmarks.put("test-A", context.benchmarkTest());
        benchmarks.put("test-B", new Strategy2DataLayout(root).contextTestB());
        List<Path> tables = new ArrayList<>();
        for (Map.Entry<String, Path> benchmark : benchmarks.entrySet()) {
            Path source = benchmark.getValue();
            tables.add(evaluate.evaluateEngine(RUN_NAME, weights.file(), weights.tokenizer(), benchmark.getKey(),
                    source, 0, -1));
            tables.add(evaluate.evaluateExternal("mozc", benchmark.getKey(), source, 0, -1));
            tables.add(evaluate.evaluateExternal("anthy", benchmark.getKey(), source, 0, -1));
        }
        Path metrics = evaluation.resolve("metrics.tsv");
        EngineEvaluation.combine(tables, metrics);
        return new AccuracyTable(metrics);
    }

    /**
     * Step 2: makes the hiragana-kanji pair intermediate data from the XML dump file.
     *
     * <p>The whole dump is converted, because it does not take long. The result is the chunk files
     * {@code ROOT/wikipedia/2-pair-intermediate/wiki_0000000.tsv} and so on, whose reading column is empty.</p>
     *
     * <p>The articles are read in the order of the dump, and every {@value #PARAGRAPHS_PER_CHUNK} paragraphs make
     * one chunk. Each paragraph is cut into sentences at 。, and each sentence is one row. The rows of one paragraph
     * share one page number. The chunks are the same as the ones made before by {@code WikiTextExtractor} and
     * {@code WikiToChunks} with 200 paragraphs per chunk.</p>
     *
     * @param dump the dump file made by {@link #step1()}
     * @return the chunks of the whole dump
     * @throws IOException if the dump cannot be read or a chunk cannot be written
     */
    public PairIntermediateChunks step2(WikipediaDump dump) throws IOException {
        Files.createDirectories(wiki.pairIntermediate.dir);
        List<Path> chunks = new ArrayList<>();
        List<String> paragraphs = new ArrayList<>(PARAGRAPHS_PER_CHUNK);
        try (WikiTextExtractor.Articles articles = new WikiTextExtractor.Articles(dump.file())) {
            while (articles.hasNext()) {
                for (String paragraph : articles.next().paragraphs()) {
                    paragraphs.add(paragraph);
                    if (paragraphs.size() == PARAGRAPHS_PER_CHUNK) {
                        chunks.add(writeChunk(chunks.size(), paragraphs));
                        paragraphs.clear();
                    }
                }
            }
        }
        if (!paragraphs.isEmpty()) {
            chunks.add(writeChunk(chunks.size(), paragraphs));
        }
        logger.info("Step 2 wrote " + chunks.size() + " chunks into " + wiki.pairIntermediate.dir);
        return new PairIntermediateChunks(List.copyOf(chunks));
    }

    /**
     * Step 3: takes out of the hiragana-kanji pair intermediate data the 1/5 that strategy 1 uses.
     *
     * <p>The 1/5 is the chunks whose numbers end in 0 or 5. The chunks are numbered in the order of the dump, so
     * choosing by the last digit takes chunks evenly from the beginning to the end of Wikipedia.</p>
     *
     * @param all the chunks of the whole dump, made by {@link #step2(WikipediaDump)}
     * @return the chunks whose numbers end in 0 or 5
     */
    public PairIntermediateChunks step3(PairIntermediateChunks all) {
        List<Path> oneFifth = new ArrayList<>();
        for (Path chunk : all.chunks()) {
            int lastDigit = chunkNumber(chunk) % 10;
            if (lastDigit == 0 || lastDigit == 5) {
                oneFifth.add(chunk);
            }
        }
        logger.info("Step 3 took " + oneFifth.size() + " of " + all.chunks().size() + " chunks");
        return new PairIntermediateChunks(List.copyOf(oneFifth));
    }

    /**
     * Step 4: makes the bunsetsu data by having Gemma 4 write the readings and the bunsetsu boundaries of the 1/5 of
     * the hiragana-kanji pair intermediate data.
     *
     * <p>The requests go through the GPU broker {@value #GPU_BROKER_URL} to {@value #GEMMA_MODEL}, from
     * {@value #PAIR_MAKERS} makers at a time, and are marked as background work so that the broker serves
     * conversations first. For each paragraph, Gemma 4 is asked once to cut it into bunsetsu and once for every 20
     * lines to write the readings. The bunsetsu data of chunk {@code wiki_0000010.tsv} is written to
     * {@code ROOT/wikipedia/3-bunsetsu/strategy1-wiki_0000010_pairs.tsv}. A chunk whose bunsetsu data is already there
     * is skipped, so the step can be run again after a failure and does only the rest.</p>
     *
     * @param oneFifth the 1/5 of the hiragana-kanji pair intermediate data, made by
     *                 {@link #step3(PairIntermediateChunks)}
     * @return the 1/5 of the bunsetsu data
     * @throws IOException if the directory cannot be made, or the bunsetsu data of some chunk was not made; running
     *                     the step again makes only the missing chunks
     */
    public BunsetsuChunks step4(PairIntermediateChunks oneFifth) throws IOException {
        Files.createDirectories(wiki.bunsetsu.dir);
        MakePairs.make(GPU_BROKER_URL, GEMMA_MODEL, PAIR_MAKERS, oneFifth.chunks(),
                chunk -> wiki.bunsetsu.chunk(Strategy.STRATEGY1, chunkNumber(chunk)));
        List<Path> bunsetsu = new ArrayList<>();
        int missing = 0;
        for (Path chunk : oneFifth.chunks()) {
            Path file = wiki.bunsetsu.chunk(Strategy.STRATEGY1, chunkNumber(chunk));
            if (Files.exists(file)) {
                bunsetsu.add(file);
            } else {
                missing++;
            }
        }
        if (missing > 0) {
            throw new IOException("Step 4 did not make the bunsetsu data of " + missing + " of "
                    + oneFifth.chunks().size() + " chunks; run step 4 again to make them");
        }
        logger.info("Step 4 made the bunsetsu data of " + bunsetsu.size() + " chunks in " + wiki.bunsetsu.dir);
        return new BunsetsuChunks(List.copyOf(bunsetsu));
    }

    /**
     * Step 5: makes the dictionary-fixed bunsetsu data by fixing the obvious errors of the 1/5 of the bunsetsu data
     * with dictionaries.
     *
     * <p>The reading of each bunsetsu is checked with KANJIDIC2 and JMdict. A reading they cannot explain is replaced
     * by the reading of Sudachi. A row that still has a bunsetsu they cannot explain gets {@code skip} in its fifth
     * column; it is not made into a row of the context data, but is used as the sentence before the cursor of the
     * next row. No row is removed. The work is done by {@code clean-readings} with {@value #CLEAN_READINGS_WORKERS}
     * threads. Each chunk keeps its name, such as
     * {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-wiki_0000010_pairs.tsv}, and every changed reading is
     * written to {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-changes.tsv}.</p>
     *
     * @param bunsetsu the 1/5 of the bunsetsu data, made by {@link #step4(PairIntermediateChunks)}
     * @return the 1/5 of the dictionary-fixed bunsetsu data
     * @throws IOException if a dictionary or a chunk cannot be read, or a chunk cannot be written
     */
    public DictFixedBunsetsuChunks step5(BunsetsuChunks bunsetsu) throws IOException {
        try (SudachiSegmenter.Loaded sudachi = new SudachiSegmenter.Loaded(dictionaries.sudachiDict())) {
            CleanReadingsOp.execute(bunsetsu.chunks(), wiki.dictFixedBunsetsu.dir,
                    wiki.dictFixedBunsetsu.changes(Strategy.STRATEGY1), dictionaries.kanjidic(),
                    dictionaries.jmdict(), CLEAN_READINGS_WORKERS, 0, sudachi::newSegmenter, System.out);
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Step 5 failed", e);
        }
        List<Path> fixed = new ArrayList<>();
        for (Path file : bunsetsu.chunks()) {
            fixed.add(wiki.dictFixedBunsetsu.dir.resolve(file.getFileName()));
        }
        return new DictFixedBunsetsuChunks(List.copyOf(fixed));
    }

    /**
     * Step 6: splits the 1/5 of the dictionary-fixed bunsetsu data into (1) the training data, (2) the training-loss
     * data and (3) the benchmark test data.
     *
     * <p>The purpose of a chunk is decided by the CRC32 of its name {@code <chunk>_pairs.tsv} modulo 100: 0 is the
     * training-loss data, 1 is the benchmark test data and the rest is the training data. The split is by chunk, so a
     * sentence that is also in another chunk (a set phrase, a quotation, a copied text) would stay in both. Rows whose
     * {@code kanji} column equals a row of the benchmark test data are therefore removed from the training data and
     * the training-loss data, with {@code drop-eval-sentences}, to keep the meaning of the benchmark test clear.</p>
     *
     * <p>The purpose depends only on the chunk name, so the split can also be made on the hiragana-kanji pair
     * intermediate data before Gemma 4 writes the readings, as the earlier record of strategy 1 did.</p>
     *
     * <p>Each of the three files is the heading line of the chunks and then the rows of its chunks, in the order of
     * the chunk names. The benchmark test data is therefore test-A. Only the Wikipedia benchmark test data is
     * compared, since strategy 1 does not use FineWeb-2.</p>
     *
     * @param fixed the 1/5 of the dictionary-fixed bunsetsu data, made by {@link #step5(BunsetsuChunks)}
     * @return the training data, the training-loss data and the benchmark test data
     * @throws IOException if a chunk cannot be read or a file cannot be written
     */
    public SplitDictFixedBunsetsu step6(DictFixedBunsetsuChunks fixed) throws IOException {
        ChunksByPurpose chunks = ChunksByPurpose.of(fixed.chunks(), Strategy1::purposeOf);
        SplitDictFixedBunsetsu split = new SplitDictFixedBunsetsu(
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.TRAIN),
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.VALID),
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.EVAL));
        Set<String> benchmarkSentences = writeTestA(chunks.benchmarkTest(), split.benchmarkTest());
        BunsetsuRows.concatenate(chunks.training(), split.training(), benchmarkSentences);
        BunsetsuRows.concatenate(chunks.trainingLoss(), split.trainingLoss(), benchmarkSentences);
        return split;
    }

    /**
     * Step 7: makes the context data by adding the preceding context in front of each row of the dictionary-fixed
     * bunsetsu data. This is done for each of the training data, the training-loss data and the benchmark test
     * data.
     *
     * <p>The options are those of the release in the README: 100 characters of context, and 20 percent of the
     * training rows get a twin that stops inside the kana tail of the last bunsetsu. The readings are made
     * hiragana.</p>
     *
     * @param split the training data, the training-loss data and the benchmark test data of the dictionary-fixed
     *              bunsetsu data, made by {@link #step6(DictFixedBunsetsuChunks)}
     * @return the training data, the training-loss data and the benchmark test data of the context data
     * @throws IOException if a file cannot be read or written
     */
    public SplitContextData step7(SplitDictFixedBunsetsu split) throws IOException {
        SplitContextData context = new SplitContextData(
                wiki.context.file(Strategy.STRATEGY1, Purpose.TRAIN),
                wiki.context.file(Strategy.STRATEGY1, Purpose.VALID),
                wiki.context.file(Strategy.STRATEGY1, Purpose.EVAL));
        Files.createDirectories(wiki.context.dir);
        ContextDataBuilder.Options options = new ContextDataBuilder.Options();
        options.contextChars = CONTEXT_CHARS;
        options.partialEndPercent = 20;
        options.hiraganaSource = true;
        ContextDataBuilder.buildSplit(split.training(), "train", context.training(), options, System.out);
        ContextDataBuilder.buildSplit(split.trainingLoss(), "valid", context.trainingLoss(), options, System.out);
        ContextDataBuilder.buildSplit(split.benchmarkTest(), "test", context.benchmarkTest(), options, System.out);
        return context;
    }

    /**
     * Step 8: trains the model {@value #RUN_NAME} on B200 with {@link #TRAINING_JOB}, and waits until it ends. The
     * training loss is computed on the training-loss data after each epoch. This must be run on at022vm02, where
     * {@code sbatch} submits to the B200 nodes, with the context data under the root there.
     *
     * @param context the context data made by {@link #step7(SplitDictFixedBunsetsu)}; its training data and
     *                training-loss data are used
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the job cannot be submitted or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public Checkpoint step8(SplitContextData context) throws IOException, InterruptedException {
        return TRAINING_JOB.submitAndWait(context.training(), context.trainingLoss());
    }

    /**
     * Step 9: converts the checkpoint into the weight file that SLM-IME reads, with {@link WeightExporter}. This must
     * be run on at022vm02, where the checkpoint and {@code export_weights.py} are.
     *
     * @param checkpoint the checkpoint made by {@link #step8(SplitContextData)}
     * @return the weight file and the character table of the model
     * @throws IOException          if the conversion fails
     * @throws InterruptedException if the wait for the conversion is interrupted
     */
    public WeightFile step9(Checkpoint checkpoint) throws IOException, InterruptedException {
        return WeightExporter.export(TRAINING_JOB, checkpoint, CONTEXT_CHARS);
    }

    /**
     * Writes one chunk of the hiragana-kanji pair intermediate data.
     *
     * @param chunk      the number of the chunk
     * @param paragraphs the paragraphs of the chunk, which become its pages 1, 2, ...
     * @return the path of the written chunk
     * @throws IOException if the chunk cannot be written
     */
    private Path writeChunk(int chunk, List<String> paragraphs) throws IOException {
        Path file = wiki.pairIntermediate.chunk(chunk);
        WikiToChunks.writeChunk(file, paragraphs);
        return file;
    }

    /**
     * Writes the benchmark test data, test-A: the heading line and then the rows of the benchmark test chunks, in the
     * order of their names. When all 83 benchmark test chunks of the dump of 2026-07-01 are given, the file is the same
     * as the published test-A; this is logged.
     *
     * @param chunks the benchmark test chunks, in the order of their names
     * @param out    the file to write
     * @return the sentences of test-A, to drop from the training data and the training-loss data
     * @throws IOException if a chunk cannot be read or the file cannot be written
     */
    static Set<String> writeTestA(List<Path> chunks, Path out) throws IOException {
        BunsetsuRows.concatenate(chunks, out, Set.of());
        BunsetsuRows.logIfSame(out, WikipediaDataLayout.TEST_A, WikipediaDataLayout.TEST_A_SHA256);
        return BunsetsuRows.sentencesOf(out);
    }
}
