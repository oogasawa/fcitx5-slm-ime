package com.github.oogasawa.slmime.dataprocessing.testa;

import com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor;
import com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks;
import com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs;
import com.github.oogasawa.slmime.dataprocessing.plan.procedure.Strategy1;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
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
 * Makes the Wikipedia benchmark file test-A ({@value DataLayout#TEST_A}) from the dump {@link Strategy1#WIKIPEDIA_DUMP}.
 *
 * <p>The forms of data, in order; each stage writes one form into its directory of {@link DataLayout} and the next
 * stage reads it, so a run can start from any of them:</p>
 * <ol>
 * <li>raw data: the dump;</li>
 * <li>pair-intermediate data: chunks of {@value #PARAGRAPHS_PER_CHUNK} paragraphs, {@code wiki_NNNNNNN.tsv};</li>
 * <li>bunsetsu data: {@code wiki_NNNNNNN_pairs.tsv}, written by the language model (Gemma 4);</li>
 * <li>dictionary-fixed bunsetsu data: the same files with the readings fixed with the dictionary.</li>
 * </ol>
 * <p>test-A is the heading line and then the rows of the evaluation chunks of (4), in the order of their names.</p>
 *
 * <p>A chunk is for evaluation if its name ends in 0 or 5 (the fifth of the chunks that went through Gemma 4) and
 * its purpose is {@link Purpose#EVAL} (CRC32 of {@code wiki_NNNNNNN_pairs.tsv} modulo 100 is 1). In the run that made
 * test-A, all 10,118 chunks whose names end in 0 or 5 went through Gemma 4 and the dictionary, and the 83 evaluation
 * chunks were chosen afterwards. Here they are chosen first: the choice depends on the name only and both stages work
 * on each chunk alone, so the files are the same.</p>
 */
public final class TestA {

    public static final int PARAGRAPHS_PER_CHUNK = 200;

    /** Writes bunsetsu data (3) into a directory for chunks of pair-intermediate data (2); returns the directory. */
    @FunctionalInterface
    public interface BunsetsuMaker {
        Path make(List<Path> chunks, Path outDir) throws Exception;
    }

    /** Writes dictionary-fixed bunsetsu data (4) for all the bunsetsu data (3) of a directory; returns outDir. */
    @FunctionalInterface
    public interface DictionaryFix {
        Path fix(Path bunsetsuDir, Path outDir) throws Exception;
    }

    private TestA() {
    }

    /** The whole pipeline, from the dump to test-A. */
    public static Path fromDump(Path dump, DataLayout work, int paragraphsPerChunk, BunsetsuMaker llm,
            DictionaryFix dictionary) throws Exception {
        Path pairIntermediate;
        try (Stream<WikiTextExtractor.Article> articles = WikiTextExtractor.articles(dump)) {
            pairIntermediate = writeChunks(work.dir(Origin.WIKIPEDIA, Form.PAIR_INTERMEDIATE), articles
                    .flatMap(article -> article.paragraphs().stream())
                    .gather(Gatherers.windowFixed(paragraphsPerChunk)));
        }
        return fromPairIntermediate(pairIntermediate, work, llm, dictionary);
    }

    /** From pair-intermediate data (2): only the evaluation chunks go to the language model. */
    public static Path fromPairIntermediate(Path pairIntermediate, DataLayout work, BunsetsuMaker llm,
            DictionaryFix dictionary) throws Exception {
        List<Path> eval = evaluation(pairIntermediate);
        Path bunsetsu = llm.make(eval, work.dir(Origin.WIKIPEDIA, Purpose.EVAL, Form.BUNSETSU));
        for (Path chunk : eval) {
            Path pairs = MakePairs.pairsOf(chunk, bunsetsu);
            if (!Files.exists(pairs) || Files.size(pairs) == 0) {
                throw new IOException("no bunsetsu data for " + chunk.getFileName() + ": " + pairs);
            }
        }
        return fromBunsetsu(bunsetsu, work, dictionary);
    }

    /**
     * From bunsetsu data (3): the evaluation chunks are copied into the evaluation bunsetsu directory, unless they are
     * there already, and fixed with the dictionary.
     */
    public static Path fromBunsetsu(Path bunsetsu, DataLayout work, DictionaryFix dictionary) throws Exception {
        Path evalBunsetsu = work.dir(Origin.WIKIPEDIA, Purpose.EVAL, Form.BUNSETSU);
        if (!sameDir(bunsetsu, evalBunsetsu)) {
            Files.createDirectories(evalBunsetsu);
            for (Path pairs : evaluation(bunsetsu)) {
                Files.copy(pairs, evalBunsetsu.resolve(pairs.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return fromDictFixedBunsetsu(
                dictionary.fix(evalBunsetsu, work.dir(Origin.WIKIPEDIA, Purpose.EVAL, Form.DICT_FIXED_BUNSETSU)), work);
    }

    /** From dictionary-fixed bunsetsu data (4): test-A. */
    public static Path fromDictFixedBunsetsu(Path dictFixed, DataLayout work) throws IOException {
        Files.createDirectories(work.benchmarks());
        return writeTestA(evaluation(dictFixed), work.testA());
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

    /** The evaluation chunks of a directory, in the order of their names. */
    static List<Path> evaluation(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().startsWith("wiki_"))
                    .filter(f -> f.getFileName().toString().endsWith(".tsv"))
                    .filter(TestA::isEvaluation)
                    .sorted()
                    .toList();
        }
    }

    private static String stem(Path chunk) {
        return chunk.getFileName().toString().replaceFirst("\\.tsv$", "").replaceFirst("_pairs$", "");
    }

    /** Writes each window of paragraphs as chunk wiki_0000000.tsv, wiki_0000001.tsv, ... of {@code dir}. */
    static Path writeChunks(Path dir, Stream<List<String>> windows) throws IOException {
        Files.createDirectories(dir);
        AtomicInteger index = new AtomicInteger();
        windows.forEachOrdered(window -> {
            try {
                WikiToChunks.writeChunk(dir.resolve(WikiToChunks.chunkName(index.getAndIncrement())), window);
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
        DataLayout work = new DataLayout(Path.of(o.get("--work")));

        BunsetsuMaker llm = o.containsKey("--bunsetsu-done") ? (chunks, outDir) -> {
            Files.createDirectories(outDir);
            Path done = Path.of(o.get("--bunsetsu-done"));
            for (Path chunk : chunks) {
                Path pairs = MakePairs.pairsOf(chunk, done);
                Files.copy(pairs, outDir.resolve(pairs.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
            return outDir;
        } : (chunks, outDir) -> {
            MakePairs.make(required(o, "--url"), required(o, "--model"),
                    Integer.parseInt(o.getOrDefault("--workers", "8")), chunks, outDir);
            return outDir;
        };
        DictionaryFix dictionary = (bunsetsuDir, outDir) -> {
            try (SudachiSegmenter.Loaded sudachi = new SudachiSegmenter.Loaded(Path.of(required(o, "--sudachi-dict")))) {
                CleanReadingsOp.execute(bunsetsuDir, outDir, Path.of(required(o, "--kanjidic")),
                        Path.of(required(o, "--jmdict")), Integer.parseInt(o.getOrDefault("--dict-workers", "8")), 0,
                        sudachi::newSegmenter, new PrintStream(System.out, true, StandardCharsets.UTF_8));
            }
            return outDir;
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
