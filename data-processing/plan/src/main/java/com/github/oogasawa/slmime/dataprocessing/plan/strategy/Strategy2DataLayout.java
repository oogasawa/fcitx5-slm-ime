package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.data.ReadingDictionaries;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The places of all data of strategy 2; {@link Strategy2} asks this class and nothing else.
 *
 * <p>Strategy 2 uses two origins, Wikipedia and FineWeb-2. The data of one origin is placed by the layout of that
 * origin, which this class has in it and asks: {@link WikipediaDataLayout} and {@link Fineweb2DataLayout}. The
 * dictionaries are placed by {@link DictionaryLayout}. The data made from both origins together cannot be given to
 * one origin, so this class places it itself, in its own tree:</p>
 * <pre>
 * ROOT/strategy2/                            Strategy2DataLayout
 * ├── 4-dict-fixed-bunsetsu/                 dictFixedBunsetsu(TRAIN), dictFixedBunsetsu(VALID)
 * │   └── strategy2-train.tsv …
 * ├── 5-context/                             context(TRAIN), context(VALID)
 * │   └── strategy2-train.tsv …
 * └── 6-hint/                                hint(TRAIN), hint(VALID), hintTestA(), hintTestB()
 *     └── strategy2-train.tsv …
 * </pre>
 *
 * <p>The data of one origin:</p>
 * <table>
 * <caption>The data that the layouts of the origins place</caption>
 * <tr><th>Data</th><th>Method</th><th>Place</th></tr>
 * <tr><td>hiragana-kanji pair intermediate data</td><td>{@link #wikipediaPairIntermediateDir()},
 *     {@link #fineweb2PairIntermediateDir()}</td><td>{@code ROOT/wikipedia/2-pair-intermediate/},
 *     {@code ROOT/fineweb2/2-pair-intermediate/}</td></tr>
 * <tr><td>bunsetsu data of a chunk, written by Qwen3.8</td><td>{@link #bunsetsuChunk(Path)}</td>
 *     <td>{@code ROOT/wikipedia/3-bunsetsu/strategy2-wiki_0000000_pairs.tsv},
 *     {@code ROOT/fineweb2/3-bunsetsu/strategy2-fw_0000000_pairs.tsv}</td></tr>
 * <tr><td>dictionary-fixed bunsetsu data of a chunk</td><td>{@link #dictFixedBunsetsuChunk(Path)},
 *     {@link #dictFixedBunsetsuChunks()}</td><td>{@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy2-wiki_…},
 *     {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-fw_…}</td></tr>
 * <tr><td>record of the readings the dictionary fixed, one for each origin</td><td>{@link #changes(Path)}</td>
 *     <td>{@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy2-changes.tsv},
 *     {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-changes.tsv}</td></tr>
 * <tr><td>test-A</td><td>{@link #dictFixedBunsetsuTestA()}, {@link #contextTestA()}</td>
 *     <td>{@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-eval.tsv},
 *     {@code ROOT/wikipedia/5-context/strategy1-eval.tsv}</td></tr>
 * <tr><td>test-B</td><td>{@link #dictFixedBunsetsuTestB()}, {@link #contextTestB()}</td>
 *     <td>{@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-eval.tsv},
 *     {@code ROOT/fineweb2/5-context/strategy2-eval.tsv}</td></tr>
 * </table>
 */
public final class Strategy2DataLayout {

    /** The name of a chunk of the hiragana-kanji pair intermediate data: the origin and the number. */
    private static final Pattern PAIR_CHUNK_NAME = Pattern.compile("(wiki|fw)_(\\d{7})\\.tsv");

    /** The name of a chunk of the bunsetsu data of strategy 2: the origin and the number. */
    private static final Pattern BUNSETSU_CHUNK_NAME = Pattern.compile("strategy2-(wiki|fw)_(\\d{7})_pairs\\.tsv");

    /** {@code ROOT/strategy2/}. */
    private final Path dir;

    /** The layout of the data of Wikipedia. */
    private final WikipediaDataLayout wiki;

    /** The layout of the data of FineWeb-2. */
    private final Fineweb2DataLayout fineweb2;

    /** The layout of the dictionaries. */
    private final DictionaryLayout dictionaries;

    /**
     * Creates the layout of strategy 2 under a root.
     *
     * @param root the directory that has {@code wikipedia/}, {@code fineweb2/}, {@code dictionaries/} and
     *             {@code strategy2/} in it
     */
    public Strategy2DataLayout(Path root) {
        this.dir = root.resolve("strategy2");
        this.wiki = new WikipediaDataLayout(root);
        this.fineweb2 = new Fineweb2DataLayout(root);
        this.dictionaries = new DictionaryLayout(root);
    }

    /**
     * Returns the place of the bunsetsu data that Qwen3.8 wrote for a chunk.
     *
     * @param pairChunk a chunk of the hiragana-kanji pair intermediate data, such as {@code wiki_0000010.tsv}
     * @return {@code ROOT/wikipedia/3-bunsetsu/strategy2-wiki_0000010_pairs.tsv}, or the same in
     *         {@code ROOT/fineweb2/} for {@code fw_0000010.tsv}
     * @throws IllegalArgumentException if the file name is not the name of a chunk
     */
    public Path bunsetsuChunk(Path pairChunk) {
        Matcher m = match(PAIR_CHUNK_NAME, pairChunk);
        int number = Integer.parseInt(m.group(2));
        return isWikipedia(m) ? wiki.bunsetsu.chunk(Strategy.STRATEGY2, number)
                : fineweb2.bunsetsu.chunk(Strategy.STRATEGY2, number);
    }

    /**
     * Returns the place of the record of the readings that the dictionary fixed, for the origin of a chunk.
     *
     * @param bunsetsuChunk the bunsetsu data of a chunk, such as {@code strategy2-wiki_0000010_pairs.tsv}
     * @return {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy2-changes.tsv}, or the same in
     *         {@code ROOT/fineweb2/} for a chunk of FineWeb-2
     * @throws IllegalArgumentException if the file name is not the name of a chunk of strategy 2
     */
    public Path changes(Path bunsetsuChunk) {
        return isWikipedia(match(BUNSETSU_CHUNK_NAME, bunsetsuChunk))
                ? wiki.dictFixedBunsetsu.changes(Strategy.STRATEGY2)
                : fineweb2.dictFixedBunsetsu.changes(Strategy.STRATEGY2);
    }

    /**
     * Returns the chunk name that decides the purpose of a chunk of strategy 2, the name without
     * {@code strategy2-}, so that the split is that of the chunk names the Qwen3.8 job wrote.
     *
     * @param bunsetsuChunk the bunsetsu data of a chunk, such as {@code strategy2-wiki_0000010_pairs.tsv}
     * @return {@code wiki_0000010_pairs.tsv}
     * @throws IllegalArgumentException if the file name is not the name of a chunk of strategy 2
     */
    public static String chunkName(Path bunsetsuChunk) {
        Matcher m = match(BUNSETSU_CHUNK_NAME, bunsetsuChunk);
        return m.group(1) + "_" + m.group(2) + "_pairs.tsv";
    }

    /**
     * Returns the table of common words of the hints like the user's choices.
     *
     * @return {@code ROOT/dictionaries/common_words3.tsv}
     */
    public Path commonWords() {
        return dictionaries.commonWords();
    }

    /**
     * Returns the place of the context data of both origins together.
     *
     * @param purpose {@link Purpose#TRAIN} or {@link Purpose#VALID}
     * @return {@code ROOT/strategy2/5-context/strategy2-train.tsv} or {@code strategy2-valid.tsv}
     * @throws IllegalArgumentException for another purpose; the benchmark test data are test-A and test-B
     */
    public Path context(Purpose purpose) {
        return merged("5-context", purpose);
    }

    /**
     * Returns the place of the context data of test-A, made by step 7 of strategy 1.
     *
     * @return {@code ROOT/wikipedia/5-context/strategy1-eval.tsv}
     */
    public Path contextTestA() {
        return wiki.context.file(Strategy.STRATEGY1, Purpose.EVAL);
    }

    /**
     * Returns the place of the context data of test-B, made by step 7 of strategy 2.
     *
     * @return {@code ROOT/fineweb2/5-context/strategy2-eval.tsv}
     */
    public Path contextTestB() {
        return fineweb2.context.file(Strategy.STRATEGY2, Purpose.EVAL);
    }

    /**
     * Returns the place of the dictionary-fixed bunsetsu data of both origins together.
     *
     * @param purpose {@link Purpose#TRAIN} or {@link Purpose#VALID}
     * @return {@code ROOT/strategy2/4-dict-fixed-bunsetsu/strategy2-train.tsv} or {@code strategy2-valid.tsv}
     * @throws IllegalArgumentException for another purpose; the benchmark test data are test-A and test-B
     */
    public Path dictFixedBunsetsu(Purpose purpose) {
        return merged("4-dict-fixed-bunsetsu", purpose);
    }

    /**
     * Returns the place of the dictionary-fixed bunsetsu data of a chunk.
     *
     * @param bunsetsuChunk the bunsetsu data of the chunk, such as {@code strategy2-wiki_0000010_pairs.tsv}
     * @return {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy2-wiki_0000010_pairs.tsv}, or the same in
     *         {@code ROOT/fineweb2/} for a chunk of FineWeb-2
     * @throws IllegalArgumentException if the file name is not the name of a chunk of strategy 2
     */
    public Path dictFixedBunsetsuChunk(Path bunsetsuChunk) {
        Matcher m = match(BUNSETSU_CHUNK_NAME, bunsetsuChunk);
        int number = Integer.parseInt(m.group(2));
        return isWikipedia(m) ? wiki.dictFixedBunsetsu.chunk(Strategy.STRATEGY2, number)
                : fineweb2.dictFixedBunsetsu.chunk(Strategy.STRATEGY2, number);
    }

    /**
     * Returns the dictionary-fixed bunsetsu data of all chunks of strategy 2 that are there, of both origins.
     *
     * @return the chunks, in the order of their file names: those of FineWeb-2 and then those of Wikipedia
     * @throws IOException if a directory cannot be read
     */
    public List<Path> dictFixedBunsetsuChunks() throws IOException {
        List<Path> chunks = new ArrayList<>();
        chunks.addAll(list(wiki.dictFixedBunsetsu.dir));
        chunks.addAll(list(fineweb2.dictFixedBunsetsu.dir));
        chunks.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return chunks;
    }

    /**
     * Returns the place of the dictionary-fixed bunsetsu data of test-A, made by step 6 of strategy 1.
     *
     * @return {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-eval.tsv}
     */
    public Path dictFixedBunsetsuTestA() {
        return wiki.dictFixedBunsetsu.file(Strategy.STRATEGY1, Purpose.EVAL);
    }

    /**
     * Returns the place of the dictionary-fixed bunsetsu data of test-B.
     *
     * @return {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-eval.tsv}
     */
    public Path dictFixedBunsetsuTestB() {
        return fineweb2.dictFixedBunsetsu.file(Strategy.STRATEGY2, Purpose.EVAL);
    }

    /**
     * Returns the reading dictionaries that step 5 uses, downloading those that are not there.
     *
     * @return the dictionaries under {@code ROOT/dictionaries/}
     * @throws IOException          if a dictionary cannot be downloaded or written
     * @throws InterruptedException if a download is interrupted
     */
    public ReadingDictionaries ensureReadingDictionaries() throws IOException, InterruptedException {
        return dictionaries.ensureReadingDictionaries();
    }

    /**
     * Returns the directory of the evaluation of the engine: the weight files' measurements, the engine program
     * {@code bin/conversion-dump} and the tables of the earlier runs.
     *
     * @return {@code ROOT/evaluation}
     */
    public Path evaluationDir() {
        return dir.getParent().resolve("evaluation");
    }

    /**
     * Returns the directory of the samples of FineWeb-2 that step 2 of strategy 2 takes.
     *
     * @return {@code ROOT/fineweb2/2-pair-intermediate/}
     */
    public Path fineweb2PairIntermediateDir() {
        return fineweb2.pairIntermediate.dir;
    }

    /**
     * Returns the table of hard words of the dictionary hints.
     *
     * @return {@code ROOT/dictionaries/hard_words2b_jmed.tsv}
     */
    public Path hardWords() {
        return dictionaries.hardWords();
    }

    /**
     * Returns the place of the hint data of both origins together.
     *
     * @param purpose {@link Purpose#TRAIN} or {@link Purpose#VALID}
     * @return {@code ROOT/strategy2/6-hint/strategy2-train.tsv} or {@code strategy2-valid.tsv}
     * @throws IllegalArgumentException for another purpose; the benchmark test data are test-A and test-B
     */
    public Path hint(Purpose purpose) {
        return merged("6-hint", purpose);
    }

    /**
     * Returns the place of the context data of test-A with hints, made from {@link #contextTestA()}.
     *
     * @return {@code ROOT/strategy2/6-hint/strategy2-test-A.tsv}
     */
    public Path hintTestA() {
        return dir.resolve("6-hint").resolve("strategy2-test-A.tsv");
    }

    /**
     * Returns the place of the context data of test-B with hints, made from {@link #contextTestB()}.
     *
     * @return {@code ROOT/strategy2/6-hint/strategy2-test-B.tsv}
     */
    public Path hintTestB() {
        return dir.resolve("6-hint").resolve("strategy2-test-B.tsv");
    }

    /**
     * Tells whether a matched chunk name is of Wikipedia.
     *
     * @param m a successful match of a chunk name whose group 1 is the origin
     * @return whether the origin is {@code wiki}
     */
    private static boolean isWikipedia(Matcher m) {
        return m.group(1).equals("wiki");
    }

    /**
     * Returns the files of a directory that are named as bunsetsu data of a chunk.
     *
     * @param dir the directory
     * @return the files, in no particular order; empty if there is no such directory
     * @throws IOException if the directory cannot be read
     */
    private static List<Path> list(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> BUNSETSU_CHUNK_NAME.matcher(p.getFileName().toString()).matches()).toList();
        }
    }

    /**
     * Matches the name of a file.
     *
     * @param pattern the pattern of chunk names
     * @param file    the file
     * @return the successful match
     * @throws IllegalArgumentException if the name does not match
     */
    private static Matcher match(Pattern pattern, Path file) {
        Matcher m = pattern.matcher(file.getFileName().toString());
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a chunk of strategy 2: " + file);
        }
        return m;
    }

    /**
     * Returns the place of a file of strategy 2 that holds the data of both origins.
     *
     * @param form    the directory of the form of the data, under the directory of strategy 2
     * @param purpose training or training-loss
     * @return {@code FORM/strategy2-PURPOSE.tsv}
     * @throws IllegalArgumentException if the purpose is another one
     */
    private Path merged(String form, Purpose purpose) {
        if (purpose != Purpose.TRAIN && purpose != Purpose.VALID) {
            throw new IllegalArgumentException("Strategy 2 has no data of both origins for " + purpose
                    + "; its benchmark test data are test-A and test-B");
        }
        return dir.resolve(form)
                .resolve(Strategy.STRATEGY2.fileName + "-" + purpose.name().toLowerCase(Locale.ROOT) + ".tsv");
    }

    /**
     * Returns the directory of the hiragana-kanji pair intermediate data of Wikipedia, made by step 2 of strategy 1.
     *
     * @return {@code ROOT/wikipedia/2-pair-intermediate/}
     */
    public Path wikipediaPairIntermediateDir() {
        return wiki.pairIntermediate.dir;
    }
}
