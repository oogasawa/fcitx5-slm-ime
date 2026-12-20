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
import com.github.oogasawa.slmime.dataprocessing.prod.engineeval.EngineEvaluation;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
 * <p>The methods are the steps of the document "Strategy2の作業手順" ({@code Strategy2Overview_261219_oo01}), with its
 * numbers. Step 1 of the document, downloading FineWeb-2, has no method: {@link #step2(Path)} reads only the parquet
 * row groups it needs from Hugging Face, at the fixed revision {@value #FINEWEB2_REVISION}, with HTTP range requests.
 * The document has no step 3. Steps 9 and 10 are mocks and do nothing yet.</p>
 *
 * <p>The readings that Qwen3.8 wrote (step 4) are not made again: step 4 takes them from where
 * {@link Strategy2DataLayout} places them. Step 5 fixes only the chunks whose dictionary-fixed bunsetsu data is not
 * there yet.</p>
 *
 * <p>All data is placed by {@link Strategy2DataLayout}; this class asks it and nothing else.</p>
 *
 * <p>The first model of strategy 2 is version 2: it learns the context data, without dictionary hints.</p>
 */
public final class Strategy2 {

    /** The seed of {@code sample-by-length} that made test-B. */
    public static final long TEST_B_SEED = 20261216L;

    /** The least rows of each length band of test-B. */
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

    /** The shortest reading of a hint, in kana: the limit of {@code DictionaryHints} of the engine of version 4. */
    public static final int HINT_SHORTEST = 6;

    /** The fewest characters of a hinted word: the limit of the engine of version 4. */
    public static final int HINT_FEWEST_CHARS = 3;

    /** The most hints from the dictionary in a row: the limit of the engine of version 4. */
    public static final int HINT_MOST = 4;

    /** The longest source, in characters; the same as the {@code max-len} of {@link TrainingSettings#SHARED}. */
    public static final int HINT_MAX_LEN = 192;

    /** The share of the training rows, in percent, that get hints like the user's choices. */
    public static final int HINT_HISTORY_PERCENT = 60;

    /** The number of threads that make hints, few enough for a job of 32 CPUs. */
    public static final int HINT_WORKERS = 24;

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
     * Adds a sample to the directory of the excluded samples, once: links to its chunks, and the rows of its
     * {@code provenance.tsv} after the heading line of the first sample.
     *
     * @param exclude the directory of the excluded samples
     * @param sample  the directory of the sample
     * @throws IOException if the links or the table cannot be written
     */
    private static void addToExclude(Path exclude, Path sample) throws IOException {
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
        boolean first = !Files.exists(table);
        try (BufferedReader in = Files.newBufferedReader(sample.resolve("provenance.tsv"), StandardCharsets.UTF_8);
             BufferedWriter out = Files.newBufferedWriter(table, StandardCharsets.UTF_8,
                     java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND)) {
            String heading = in.readLine();
            if (first && heading != null) {
                out.write(heading);
                out.write('\n');
            }
            String line;
            while ((line = in.readLine()) != null) {
                out.write(line);
                out.write('\n');
            }
        }
        Files.createFile(added);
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
     * Step 8, hint data: puts dictionary hints in front of the sources of the context data. The training data and
     * the training-loss data get hints like the user's choices for {@link #HINT_HISTORY_PERCENT} percent of the rows;
     * the context data of test-A and test-B get dictionary hints only. The files written are those of
     * {@link Strategy2DataLayout#hint(Purpose)}, {@link Strategy2DataLayout#hintTestA()} and
     * {@link Strategy2DataLayout#hintTestB()}; the input files are not changed.
     *
     * @param layout the places of the data
     * @return the numbers of rows written, in the order training, validation, test-A, test-B
     * @throws IOException if a file cannot be read or written
     */
    public static List<HintRows.Counts> hintData(Strategy2DataLayout layout) throws IOException {
        HintRows training = new HintRows(HintRows.loadHardWords(layout.hardWords(), HINT_FEWEST_CHARS),
                HINT_SHORTEST, HINT_MOST, HINT_MAX_LEN, 0, HintRows.loadHistoryTable(layout.commonWords()),
                HINT_HISTORY_PERCENT);
        HintRows test = new HintRows(HintRows.loadHardWords(layout.hardWords(), HINT_FEWEST_CHARS),
                HINT_SHORTEST, HINT_MOST, HINT_MAX_LEN, 0, Map.of(), 0);
        Files.createDirectories(layout.hint(Purpose.TRAIN).getParent());
        List<HintRows.Counts> counts = new ArrayList<>();
        counts.add(training.convertFile(layout.context(Purpose.TRAIN), layout.hint(Purpose.TRAIN), true, HINT_WORKERS));
        counts.add(training.convertFile(layout.context(Purpose.VALID), layout.hint(Purpose.VALID), true, HINT_WORKERS));
        counts.add(test.convertFile(layout.contextTestA(), layout.hintTestA(), false, HINT_WORKERS));
        counts.add(test.convertFile(layout.contextTestB(), layout.hintTestB(), false, HINT_WORKERS));
        return counts;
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
     * Step 10: measures the conversion accuracy of the C++ engine with the weight file on the benchmark test data of
     * Wikipedia (test-A) and of FineWeb-2 (test-B), all rows, in {@link #EVALUATION_PROCESSES} process each. Mozc and
     * Anthy are not run again: their tables of the same rows, scored with the same program, are taken from
     * {@code ROOT/evaluation/full/final/} and put in the table. The table {@code metrics-strategy2-v2.tsv} (the
     * columns are those of {@link ScoreConversionsOp}) and the files of the run are in
     * {@code ROOT/evaluation/strategy2/}. This must be run where the engine program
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
                tables.add(evaluation.resolve("full/final").resolve(system + "__" + benchmark.getKey() + ".metrics.tsv"));
            }
        }
        Path metrics = out.resolve("metrics-strategy2-v2.tsv");
        EngineEvaluation.combine(tables, metrics);
        return new AccuracyTable(metrics);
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
}
