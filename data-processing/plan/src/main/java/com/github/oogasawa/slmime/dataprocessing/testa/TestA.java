package com.github.oogasawa.slmime.dataprocessing.testa;

import com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor;
import com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks;
import com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.SplitEvalOp;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.SudachiSegmenter;
import com.github.oogasawa.slmime.dataprocessing.testa.DataLayout.Form;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Gatherers;
import java.util.stream.Stream;

/**
 * Makes the Wikipedia benchmark file test-A ({@value DataLayout#TEST_A}) from the dump
 * {@value WikipediaDataLayout#DUMP} (md5 {@value WikipediaDataLayout#DUMP_MD5}).
 *
 * <p>test-A is the data of strategy 1, Wikipedia, evaluation, dictionary-fixed bunsetsu data:
 * {@code file(STRATEGY1, DICT_FIXED_BUNSETSU, EVAL)} of {@link WikipediaDataLayout}. The forms of data, in order; each
 * stage writes one form into its directory of the layout and the next stage reads it, so a run can start from any of
 * them:</p>
 * <ol>
 * <li>original data: the dump;</li>
 * <li>pair-intermediate data: chunks of {@value #PARAGRAPHS_PER_CHUNK} paragraphs, {@code wiki_NNNNNNN.tsv};</li>
 * <li>bunsetsu data: {@code strategy1-wiki_NNNNNNN_pairs.tsv}, written by the language model (Gemma 4);</li>
 * <li>dictionary-fixed bunsetsu data: the same names with the readings fixed with the dictionary.</li>
 * </ol>
 * <p>test-A is the heading line and then the rows of the evaluation chunks of (4), in the order of their names.</p>
 *
 * <p>A chunk is for evaluation if its name ends in 0 or 5 (the fifth of the chunks that strategy 1 uses) and its
 * purpose is {@link Purpose#EVAL} (CRC32 of {@code wiki_NNNNNNN_pairs.tsv} modulo 100 is 1). In the run that made
 * test-A, all 10,118 chunks whose names end in 0 or 5 went through Gemma 4 and the dictionary, and the 83 evaluation
 * chunks were chosen afterwards. Here they are chosen first: the choice depends on the name only and both stages work
 * on each chunk alone, so the files are the same.</p>
 */
public final class TestA {

    public static final int PARAGRAPHS_PER_CHUNK = 200;

    /** test-A is data of strategy 1. */
    static final Strategy STRATEGY = Strategy.STRATEGY1;

    /** Writes bunsetsu data (3), named {@code PREFIXCHUNK_pairs.tsv}, for chunks of pair-intermediate data (2). */
    @FunctionalInterface
    public interface BunsetsuMaker {
        void make(List<Path> chunks, Path outDir, String prefix) throws Exception;
    }

    /** Writes dictionary-fixed bunsetsu data (4) for the bunsetsu data (3) of a directory whose names begin with prefix. */
    @FunctionalInterface
    public interface DictionaryFix {
        void fix(Path bunsetsuDir, Path outDir, String prefix) throws Exception;
    }

    private TestA() {
    }

    /** The whole pipeline, from the dump to test-A. */
    public static Path fromDump(Path dump, WikipediaDataLayout work, int paragraphsPerChunk, BunsetsuMaker llm,
            DictionaryFix dictionary) throws Exception {
        try (Stream<WikiTextExtractor.Article> articles = WikiTextExtractor.articles(dump)) {
            writeChunks(work, articles
                    .flatMap(article -> article.paragraphs().stream())
                    .gather(Gatherers.windowFixed(paragraphsPerChunk)));
        }
        return fromPairIntermediate(work.dir(Form.PAIR_INTERMEDIATE), work, llm, dictionary);
    }

    /** From pair-intermediate data (2): only the evaluation chunks go to the language model. */
    public static Path fromPairIntermediate(Path pairIntermediate, WikipediaDataLayout work, BunsetsuMaker llm,
            DictionaryFix dictionary) throws Exception {
        List<Path> eval = evaluation(pairIntermediate, "", work);
        Path bunsetsu = work.dir(Form.BUNSETSU);
        llm.make(eval, bunsetsu, DataLayout.prefix(STRATEGY));
        for (Path chunk : eval) {
            Path pairs = bunsetsu.resolve(work.pairsName(STRATEGY, chunk));
            if (!Files.exists(pairs) || Files.size(pairs) == 0) {
                throw new IOException("no bunsetsu data for " + chunk.getFileName() + ": " + pairs);
            }
        }
        return fromBunsetsu(bunsetsu, work, dictionary);
    }

    /**
     * From bunsetsu data (3): the evaluation chunks of a directory outside the layout, named
     * {@code wiki_NNNNNNN_pairs.tsv}, are copied into the layout under the names of strategy 1, and then fixed with the
     * dictionary.
     */
    public static Path fromBunsetsu(Path bunsetsu, WikipediaDataLayout work, DictionaryFix dictionary)
            throws Exception {
        bringIn(bunsetsu, work.dir(Form.BUNSETSU), work);
        dictionary.fix(work.dir(Form.BUNSETSU), work.dir(Form.DICT_FIXED_BUNSETSU), DataLayout.prefix(STRATEGY));
        return fromDictFixedBunsetsu(work.dir(Form.DICT_FIXED_BUNSETSU), work);
    }

    /** From dictionary-fixed bunsetsu data (4): test-A, {@code file(STRATEGY1, DICT_FIXED_BUNSETSU, EVAL)}. */
    public static Path fromDictFixedBunsetsu(Path dictFixed, WikipediaDataLayout work) throws IOException {
        Path dir = work.dir(Form.DICT_FIXED_BUNSETSU);
        bringIn(dictFixed, dir, work);
        return writeTestA(evaluation(dir, DataLayout.prefix(STRATEGY), work),
                work.file(STRATEGY, Form.DICT_FIXED_BUNSETSU, Purpose.EVAL));
    }

    /** Copies the evaluation chunks of a directory outside the layout into {@code dir}, under the names of strategy 1. */
    private static void bringIn(Path from, Path dir, WikipediaDataLayout work) throws IOException {
        if (sameDir(from, dir)) {
            return;
        }
        Files.createDirectories(dir);
        for (Path pairs : evaluation(from, "", work)) {
            Files.copy(pairs, dir.resolve(DataLayout.prefix(STRATEGY) + pairs.getFileName()),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static boolean sameDir(Path a, Path b) {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    /** The purpose of a chunk, from its name ({@code wiki_NNNNNNN.tsv} or {@code wiki_NNNNNNN_pairs.tsv}). */
    public static Purpose purposeOf(Path chunk) {
        return switch (SplitEvalOp.splitOf(stem(chunk) + "_pairs.tsv", 1, 1)) {
            case "valid" -> Purpose.VALID;
            case "test" -> Purpose.EVAL;
            default -> Purpose.TRAIN;
        };
    }

    /** Whether a chunk is one of test-A: its name ends in 0 or 5 and its purpose is evaluation. */
    public static boolean isEvaluation(Path chunk) {
        String stem = stem(chunk);
        return (stem.endsWith("0") || stem.endsWith("5")) && purposeOf(chunk) == Purpose.EVAL;
    }

    /** The evaluation chunks of a directory whose names begin with {@code prefix}, in the order of their names. */
    static List<Path> evaluation(Path dir, String prefix, DataLayout layout) throws IOException {
        String begin = prefix + layout.chunkPrefix();
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().startsWith(begin))
                    .filter(f -> f.getFileName().toString().endsWith(".tsv"))
                    .filter(TestA::isEvaluation)
                    .sorted()
                    .toList();
        }
    }

    /** The name of a chunk without the strategy, {@code .tsv} and {@code _pairs}: {@code wiki_NNNNNNN}. */
    private static String stem(Path chunk) {
        return chunk.getFileName().toString().replaceFirst("^strategy\\d+-", "").replaceFirst("\\.tsv$", "")
                .replaceFirst("_pairs$", "");
    }

    /** Writes each window of paragraphs as chunk wiki_0000000.tsv, wiki_0000001.tsv, ... of pair-intermediate data. */
    static Path writeChunks(DataLayout work, Stream<List<String>> windows) throws IOException {
        Path dir = work.dir(Form.PAIR_INTERMEDIATE);
        Files.createDirectories(dir);
        AtomicInteger index = new AtomicInteger();
        windows.forEachOrdered(window -> {
            try {
                WikiToChunks.writeChunk(dir.resolve(work.chunkName(index.getAndIncrement())), window);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        return dir;
    }

    /** The heading line of the first file, then every file without its heading line, byte for byte. */
    static Path writeTestA(List<Path> chunks, Path out) throws IOException {
        if (chunks.isEmpty()) {
            throw new IOException("no evaluation chunks");
        }
        byte[] heading = null;
        try (OutputStream o = Files.newOutputStream(out)) {
            for (Path chunk : chunks) {
                byte[] bytes = Files.readAllBytes(chunk);
                int body = indexOf(bytes, (byte) '\n') + 1;
                if (body == 0) {
                    throw new IOException("no heading line: " + chunk);
                }
                byte[] h = Arrays.copyOf(bytes, body);
                if (heading == null) {
                    heading = h;
                    o.write(heading);
                } else if (!Arrays.equals(heading, h)) {
                    throw new IOException("heading line differs from the first chunk: " + chunk);
                }
                o.write(bytes, body, bytes.length - body);
            }
        }
        return out;
    }

    private static int indexOf(byte[] bytes, byte b) {
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == b) {
                return i;
            }
        }
        return -1;
    }

    static final String USAGE = """
            usage: TestA --from dump|pair-intermediate|bunsetsu|dict-fixed-bunsetsu --input PATH --work DIR
                         [--url URL --model MODEL --workers 8]                         (from dump, pair-intermediate)
                         [--bunsetsu-done DIR]   instead of the model: its bunsetsu data already written in DIR
                         [--kanjidic F --jmdict F --sudachi-dict F --dict-workers 8]  (from dump, ..., bunsetsu)
                         [--paragraphs-per-chunk 200]                                 (from dump)""";

    public static void main(String[] args) throws Exception {
        Map<String, String> o = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            if (!args[i].startsWith("--")) {
                fail("unexpected argument: " + args[i]);
            }
            o.put(args[i], args[i + 1]);
        }
        if (args.length % 2 != 0 || !o.containsKey("--from") || !o.containsKey("--input") || !o.containsKey("--work")) {
            fail("--from, --input and --work are required");
        }
        Path input = Path.of(o.get("--input"));
        WikipediaDataLayout work = new WikipediaDataLayout(Path.of(o.get("--work")));

        BunsetsuMaker llm = o.containsKey("--bunsetsu-done") ? (chunks, outDir, prefix) -> {
            Files.createDirectories(outDir);
            Path done = Path.of(o.get("--bunsetsu-done"));
            for (Path chunk : chunks) {
                Files.copy(MakePairs.pairsOf(chunk, done), MakePairs.pairsOf(chunk, outDir, prefix),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        } : (chunks, outDir, prefix) -> MakePairs.make(required(o, "--url"), required(o, "--model"),
                Integer.parseInt(o.getOrDefault("--workers", "8")), chunks, outDir, prefix);
        DictionaryFix dictionary = (bunsetsuDir, outDir, prefix) -> {
            try (SudachiSegmenter.Loaded sudachi = new SudachiSegmenter.Loaded(Path.of(required(o, "--sudachi-dict")))) {
                CleanReadingsOp.execute(bunsetsuDir, outDir, prefix, Path.of(required(o, "--kanjidic")),
                        Path.of(required(o, "--jmdict")), Integer.parseInt(o.getOrDefault("--dict-workers", "8")), 0,
                        sudachi::newSegmenter, new PrintStream(System.out, true, StandardCharsets.UTF_8));
            }
        };
        Path testA = switch (o.get("--from")) {
            case "dump" -> fromDump(input, work,
                    Integer.parseInt(o.getOrDefault("--paragraphs-per-chunk", String.valueOf(PARAGRAPHS_PER_CHUNK))),
                    llm, dictionary);
            case "pair-intermediate" -> fromPairIntermediate(input, work, llm, dictionary);
            case "bunsetsu" -> fromBunsetsu(input, work, dictionary);
            case "dict-fixed-bunsetsu" -> fromDictFixedBunsetsu(input, work);
            default -> throw fail("unknown --from: " + o.get("--from"));
        };
        try (Stream<String> lines = Files.lines(testA)) {
            System.out.println(testA + ": " + (lines.count() - 1) + " rows");
        }
    }

    private static String required(Map<String, String> o, String key) {
        String v = o.get(key);
        if (v == null || v.isBlank()) {
            throw fail(key + " is required for --from " + o.get("--from"));
        }
        return v;
    }

    private static IllegalArgumentException fail(String message) {
        System.err.println("TestA: " + message);
        System.err.println(USAGE);
        System.exit(2);
        return new IllegalArgumentException(message);
    }
}
