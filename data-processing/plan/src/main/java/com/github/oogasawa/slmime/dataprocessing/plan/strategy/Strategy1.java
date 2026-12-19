package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor;
import com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.AccuracyTable;
import com.github.oogasawa.slmime.dataprocessing.plan.data.BunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import com.github.oogasawa.slmime.dataprocessing.plan.data.DictFixedBunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs;
import com.github.oogasawa.slmime.dataprocessing.plan.data.PairIntermediateChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.ReadingDictionaries;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitDictFixedBunsetsu;
import com.github.oogasawa.slmime.dataprocessing.plan.data.WeightFile;
import com.github.oogasawa.slmime.dataprocessing.plan.data.WikipediaDump;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.DropEvalSentencesOp;
import com.github.oogasawa.slmime.dataprocessing.prod.SplitEvalOp;
import com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata.ContextDataBuilder;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.SudachiSegmenter;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strategy 1: the procedure that makes the first model, to be taken into Debian's official packages as early as
 * possible.
 *
 * <p>The model learns from 1/5 of the whole Japanese Wikipedia. FineWeb-2 is not used because of license concerns.
 * The methods {@link #step1()} to {@link #step10(WeightFile, SplitContextData)} are the steps of the document
 * "Strategy1の作業手順" ({@code Strategy1Overview_261219_oo01}), in its order. Steps 8 to 10 are mocks and do nothing yet.</p>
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
     * @param root the root directory, such as {@code ~/tmp/strategy1} for a test
     * @throws IOException          if a step fails to read or write its data
     * @throws InterruptedException if a step is interrupted
     */
    public static void run(Path root) throws IOException, InterruptedException {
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
     * @param oneFifth the 1/5 of the hiragana-kanji pair intermediate data, made by
     *                 {@link #step3(PairIntermediateChunks)}
     * <p>The requests go through the GPU broker {@value #GPU_BROKER_URL} to {@value #GEMMA_MODEL}, from
     * {@value #PAIR_MAKERS} makers at a time, and are marked as background work so that the broker serves
     * conversations first. For each paragraph, Gemma 4 is asked once to cut it into bunsetsu and once for every 20
     * lines to write the readings. The bunsetsu data of chunk {@code wiki_0000010.tsv} is written to
     * {@code ROOT/wikipedia/3-bunsetsu/strategy1-wiki_0000010_pairs.tsv}. A chunk whose bunsetsu data is already there
     * is skipped, so the step can be run again after a failure and does only the rest.</p>
     *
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
     * @param bunsetsu the 1/5 of the bunsetsu data, made by {@link #step4(PairIntermediateChunks)}
     * <p>The reading of each bunsetsu is checked with KANJIDIC2 and JMdict. A reading they cannot explain is replaced
     * by the reading of Sudachi. A row that still has a bunsetsu they cannot explain gets {@code skip} in its fifth
     * column; it is not made into a row of the context data, but is used as the sentence before the cursor of the
     * next row. No row is removed. The work is done by {@code clean-readings} with {@value #CLEAN_READINGS_WORKERS}
     * threads. Each chunk keeps its name, such as
     * {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-wiki_0000010_pairs.tsv}, and every changed reading is
     * written to {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-changes.tsv}.</p>
     *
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
        List<Path> chunks = new ArrayList<>(fixed.chunks());
        chunks.sort(null);
        List<Path> training = new ArrayList<>();
        List<Path> trainingLoss = new ArrayList<>();
        List<Path> benchmarkTest = new ArrayList<>();
        for (Path chunk : chunks) {
            switch (purposeOf(chunk)) {
                case VALID -> trainingLoss.add(chunk);
                case EVAL -> benchmarkTest.add(chunk);
                default -> training.add(chunk);
            }
        }
        SplitDictFixedBunsetsu split = new SplitDictFixedBunsetsu(
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.TRAIN),
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.VALID),
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.EVAL));
        Set<String> benchmarkSentences = new HashSet<>();
        long benchmarkRows = concatenate(benchmarkTest, split.benchmarkTest(), Set.of(), benchmarkSentences);
        long trainingRows = concatenate(training, split.training(), benchmarkSentences, null);
        long trainingLossRows = concatenate(trainingLoss, split.trainingLoss(), benchmarkSentences, null);
        logger.log(Level.INFO, "Step 6 split {0} chunks: training {1} chunks, {2} rows; training-loss {3} chunks, "
                + "{4} rows; benchmark test {5} chunks, {6} rows, {7} sentences", new Object[] {chunks.size(),
                training.size(), trainingRows, trainingLoss.size(), trainingLossRows, benchmarkTest.size(),
                benchmarkRows, benchmarkSentences.size()});
        return split;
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
     * Writes the heading line of the first chunk and then the rows of all chunks to one file, without the rows whose
     * sentence is in {@code dropped}.
     *
     * @param chunks    the chunks, in the order to write them
     * @param out       the file to write
     * @param dropped   the sentences whose rows are not written
     * @param sentences if not null, the sentences of the rows written, except empty ones, are added to it
     * @return the number of rows written, without the heading line
     * @throws IOException if a chunk cannot be read or the file cannot be written
     */
    private static long concatenate(List<Path> chunks, Path out, Set<String> dropped, Set<String> sentences)
            throws IOException {
        long rows = 0;
        long droppedRows = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            boolean headingWritten = false;
            for (Path chunk : chunks) {
                try (BufferedReader reader = Files.newBufferedReader(chunk, StandardCharsets.UTF_8)) {
                    String heading = reader.readLine();
                    if (heading != null && !headingWritten) {
                        writer.write(heading);
                        writer.write('\n');
                        headingWritten = true;
                    }
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String sentence = DropEvalSentencesOp.sentence(line);
                        if (sentence != null && dropped.contains(sentence)) {
                            droppedRows++;
                            continue;
                        }
                        if (sentences != null && sentence != null && !sentence.isEmpty()) {
                            sentences.add(sentence);
                        }
                        writer.write(line);
                        writer.write('\n');
                        rows++;
                    }
                }
            }
        }
        logger.log(Level.INFO, "Wrote {0} rows to {1}; dropped {2} rows of benchmark test sentences",
                new Object[] {rows, out, droppedRows});
        return rows;
    }

    /**
     * Step 7: makes the context data by adding the preceding context in front of each row of the dictionary-fixed
     * bunsetsu data. This is done for each of the training data, the training-loss data and the benchmark test
     * data.
     *
     * @param split the training data, the training-loss data and the benchmark test data of the dictionary-fixed
     *              bunsetsu data, made by {@link #step6(DictFixedBunsetsuChunks)}
     * <p>The options are those of the release in the README: 100 characters of context, and 20 percent of the
     * training rows get a twin that stops inside the kana tail of the last bunsetsu. The readings are made
     * hiragana.</p>
     *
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
        options.contextChars = 100;
        options.partialEndPercent = 20;
        options.hiraganaSource = true;
        ContextDataBuilder.buildSplit(split.training(), "train", context.training(), options, System.out);
        ContextDataBuilder.buildSplit(split.trainingLoss(), "valid", context.trainingLoss(), options, System.out);
        ContextDataBuilder.buildSplit(split.benchmarkTest(), "test", context.benchmarkTest(), options, System.out);
        return context;
    }

    /**
     * Step 8: trains the model on the training data. The training loss is computed on the training-loss data after
     * each epoch.
     *
     * @param context the context data made by {@link #step7(SplitDictFixedBunsetsu)}; its training data and
     *                training-loss data are used
     * @return the checkpoint of the epoch with the lowest training loss
     */
    public Checkpoint step8(SplitContextData context) {
        System.out.println("Step 8 was run.");
        return new Checkpoint(null);
    }

    /**
     * Step 9: converts the checkpoint into the weight file that SLM-IME reads.
     *
     * @param checkpoint the checkpoint made by {@link #step8(SplitContextData)}
     * @return the weight file
     */
    public WeightFile step9(Checkpoint checkpoint) {
        System.out.println("Step 9 was run.");
        return new WeightFile(null);
    }

    /**
     * Step 10: measures the conversion accuracy on the benchmark test data and compares it with Mozc and Anthy.
     *
     * @param weights the weight file made by {@link #step9(Checkpoint)}
     * @param context the context data made by {@link #step7(SplitDictFixedBunsetsu)}; its benchmark test data is
     *                used
     * @return the table of the accuracy
     */
    public AccuracyTable step10(WeightFile weights, SplitContextData context) {
        System.out.println("Step 10 was run.");
        return new AccuracyTable(null);
    }
}
