package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;

import java.nio.file.Path;
import java.util.Locale;

/**
 * The places of the data sets of origin Wikipedia, as a tree of directories; nothing else decides them. Each field is
 * a directory of the tree, and each method returns the path of a file in it.
 * <pre>
 * ROOT/wikipedia/                            WikipediaDataLayout
 * ├── 1-original/                            original
 * │   └── all.xml.bz2                        original.allXmlBz2()
 * ├── 2-pair-intermediate/                   pairIntermediate
 * │   ├── wiki_0000000.tsv …                 pairIntermediate.chunk(0)
 * │   └── strategy1-train.tsv …              pairIntermediate.file(STRATEGY1, TRAIN)
 * ├── 3-bunsetsu/                            bunsetsu
 * │   ├── strategy1-wiki_0000000_pairs.tsv … bunsetsu.chunk(STRATEGY1, 0)
 * │   └── strategy1-train.tsv …              bunsetsu.file(STRATEGY1, TRAIN)
 * ├── 4-dict-fixed-bunsetsu/                 dictFixedBunsetsu
 * │   ├── strategy1-wiki_0000000_pairs.tsv … dictFixedBunsetsu.chunk(STRATEGY1, 0)
 * │   ├── strategy1-changes.tsv              dictFixedBunsetsu.changes(STRATEGY1)
 * │   └── strategy1-train.tsv …              dictFixedBunsetsu.file(STRATEGY1, TRAIN)
 * ├── 5-context/                             context
 * │   └── strategy1-train.tsv …              context.file(STRATEGY1, TRAIN)
 * └── 6-hint/                                hint
 *     └── strategy1-train.tsv …              hint.file(STRATEGY1, TRAIN)
 * </pre>
 *
 * <h2>The files of a strategy are its own</h2>
 * <p>Every strategy writes files named with its own name, so that the files of two strategies never meet even where
 * they hold the same sentences of Wikipedia.</p>
 * <ul>
 * <li>Strategy 3 makes all the chunks of Wikipedia again with Gemma 4 (31B), the 5/5, and does not use the files of
 * strategy 1: its pair intermediate data, bunsetsu data and so on are its own files, named {@code strategy3-train.tsv},
 * {@code strategy3-valid.tsv} and so on. The chunk files of strategy 3, {@code strategy3-wiki_0000001_pairs.tsv} and
 * so on, never meet those of strategy 1.</li>
 * <li>Strategy 2 has its own files in every form. Its bunsetsu data is written by Qwen3.8, not by Gemma 4, and its
 * pair intermediate data for training is the whole of Wikipedia without the sentences of the evaluation data of
 * FineWeb-2.</li>
 * <li><b>Strategies 2 and 3 are evaluated with the evaluation data of strategy 1</b>
 * ({@code file(STRATEGY1, EVAL)} of each form); there is no evaluation file of strategy 2 or 3 of Wikipedia.</li>
 * </ul>
 */
public final class WikipediaDataLayout {

    /** The name under which {@code dictFixedBunsetsu.file(STRATEGY1, EVAL)} is published as test-A. */
    public static final String TEST_A = "wikipedia-5M_test-A.tsv";

    /**
     * The SHA-256 of test-A as published on 2026-12-16 (37,155 rows and the heading line), recorded in the document
     * the overview of the work of making the SLM-IME model.
     */
    public static final String TEST_A_SHA256 = "564f03d3c56e28a7b9eb112e84dc2b607948ee76e1189bc3fe90eae9dd6f7ded";

    /** The name under which test-B is published. */
    public static final String TEST_B = "wikipedia-5M_test-B.tsv";

    /**
     * The SHA-256 of test-B as published on 2026-12-16 (42,418 rows and the heading line), recorded in the document
     * the overview of the work of making the SLM-IME model.
     */
    public static final String TEST_B_SHA256 = "dfd642533845449193694fa3540a209195fb70a67e4858d1a6cad988bb688842";

    /** The root used when none is given: {@code ~/kkime_termdict}, on 192.168.5.13 and 192.168.5.22. */
    public static final Path DEFAULT_ROOT = Path.of(System.getProperty("user.home"), "kkime_termdict");

    /** The directory {@code ROOT/wikipedia/}. */
    public final Path dir;

    /** The directory {@code ROOT/wikipedia/1-original/}. */
    public final Original original;

    /** The directory {@code ROOT/wikipedia/2-pair-intermediate/}. */
    public final PairIntermediate pairIntermediate;

    /** The directory {@code ROOT/wikipedia/3-bunsetsu/}. */
    public final Bunsetsu bunsetsu;

    /** The directory {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/}. */
    public final DictFixedBunsetsu dictFixedBunsetsu;

    /** The directory {@code ROOT/wikipedia/5-context/}. */
    public final Context context;

    /** The directory {@code ROOT/wikipedia/6-hint/}. */
    public final Hint hint;

    /**
     * Creates the tree of the data sets of Wikipedia under {@link #DEFAULT_ROOT}.
     */
    public WikipediaDataLayout() {
        this(DEFAULT_ROOT);
    }

    /**
     * Creates the tree of the data sets of Wikipedia under a root.
     *
     * @param root the directory that has {@code wikipedia/} in it
     */
    public WikipediaDataLayout(Path root) {
        this.dir = root.resolve("wikipedia");
        this.original = new Original(dir.resolve("1-original"));
        this.pairIntermediate = new PairIntermediate(dir.resolve("2-pair-intermediate"));
        this.bunsetsu = new Bunsetsu(dir.resolve("3-bunsetsu"));
        this.dictFixedBunsetsu = new DictFixedBunsetsu(dir.resolve("4-dict-fixed-bunsetsu"));
        this.context = new Context(dir.resolve("5-context"));
        this.hint = new Hint(dir.resolve("6-hint"));
    }

    /**
     * Returns the name of a chunk without the extension.
     *
     * @param chunk the number of the chunk
     * @return {@code wiki_0000010} for 10
     */
    private static String chunkName(int chunk) {
        return String.format(Locale.ROOT, "wiki_%07d", chunk);
    }

    /**
     * Returns the name of the file of a strategy and a purpose.
     *
     * @param strategy the strategy
     * @param purpose  the purpose
     * @return {@code strategy1-train.tsv} and so on
     * @throws IllegalArgumentException if the strategy is not 1 and the purpose is evaluation
     */
    private static String fileName(Strategy strategy, Purpose purpose) {
        if (purpose == Purpose.EVAL && strategy != Strategy.STRATEGY1) {
            throw new IllegalArgumentException(
                    strategy + " is evaluated with the evaluation data of STRATEGY1; use file(STRATEGY1, EVAL)");
        }
        String head = strategy.fileName;
        return head + "-" + purpose.name().toLowerCase(Locale.ROOT) + ".tsv";
    }

    /**
     * Returns the name of the bunsetsu data file of a chunk.
     *
     * @param strategy the strategy
     * @param chunk    the number of the chunk
     * @return {@code strategy1-wiki_0000010_pairs.tsv} for strategy 1 and 10
     */
    private static String pairsName(Strategy strategy, int chunk) {
        return strategy.fileName + "-" + chunkName(chunk) + "_pairs.tsv";
    }

    /** The directory {@code 1-original/}: the original data, the dump. */
    public static final class Original {

        /** The directory {@code ROOT/wikipedia/1-original/}. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/wikipedia/1-original/}
         */
        Original(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the dump.
         *
         * @return {@code ROOT/wikipedia/1-original/all.xml.bz2}, the dump {@link com.github.oogasawa.slmime.dataprocessing.plan.data.WikipediaDump#ORIGINAL_NAME}
         */
        public Path allXmlBz2() {
            return dir.resolve("all.xml.bz2");
        }
    }

    /**
     * The directory {@code 2-pair-intermediate/}: hiragana-kanji pair intermediate data, the sentences of the dump cut
     * into chunks. The chunks are the same for every strategy, so their names have no strategy.
     */
    public static final class PairIntermediate {

        /** The directory {@code ROOT/wikipedia/2-pair-intermediate/}. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/wikipedia/2-pair-intermediate/}
         */
        PairIntermediate(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of a chunk.
         *
         * @param chunk the number of the chunk
         * @return {@code ROOT/wikipedia/2-pair-intermediate/wiki_0000010.tsv} for 10
         */
        public Path chunk(int chunk) {
            return dir.resolve(chunkName(chunk) + ".tsv");
        }

        /**
         * Returns the path of the chunks of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/wikipedia/2-pair-intermediate/strategy1-train.tsv}; for strategy 3,
         *         {@code strategy3-train.tsv} and so on
         * @throws IllegalArgumentException if the strategy is 2 or 3 and the purpose is evaluation
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /**
     * The directory {@code 3-bunsetsu/}: bunsetsu data, what the language model of a strategy wrote for the chunks
     * the strategy chose.
     */
    public static final class Bunsetsu {

        /** The directory {@code ROOT/wikipedia/3-bunsetsu/}. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/wikipedia/3-bunsetsu/}
         */
        Bunsetsu(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the bunsetsu data of a chunk.
         *
         * @param strategy the strategy
         * @param chunk    the number of the chunk
         * @return {@code ROOT/wikipedia/3-bunsetsu/strategy1-wiki_0000010_pairs.tsv} for 10
         */
        public Path chunk(Strategy strategy, int chunk) {
            return dir.resolve(pairsName(strategy, chunk));
        }

        /**
         * Returns the path of the bunsetsu data of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/wikipedia/3-bunsetsu/strategy1-train.tsv}; for strategy 3,
         *         {@code strategy3-train.tsv} and so on
         * @throws IllegalArgumentException if the strategy is 2 or 3 and the purpose is evaluation
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** The directory {@code 4-dict-fixed-bunsetsu/}: bunsetsu data with the readings fixed with the dictionary. */
    public static final class DictFixedBunsetsu {

        /** The directory {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/}. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/}
         */
        DictFixedBunsetsu(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the dictionary-fixed bunsetsu data of a chunk.
         *
         * @param strategy the strategy
         * @param chunk    the number of the chunk
         * @return {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-wiki_0000010_pairs.tsv} for 10
         */
        public Path chunk(Strategy strategy, int chunk) {
            return dir.resolve(pairsName(strategy, chunk));
        }

        /**
         * Returns the path of the record of the readings the dictionary fixed.
         *
         * @param strategy the strategy
         * @return {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-changes.tsv}
         */
        public Path changes(Strategy strategy) {
            return dir.resolve(strategy.fileName + "-changes.tsv");
        }

        /**
         * Returns the path of the dictionary-fixed bunsetsu data of a strategy and a purpose, put together. That of
         * strategy 1 and evaluation is test-A, published as {@link WikipediaDataLayout#TEST_A}.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-eval.tsv}; for strategy 3,
         *         {@code strategy3-train.tsv} and so on
         * @throws IllegalArgumentException if the strategy is 2 or 3 and the purpose is evaluation
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** The directory {@code 5-context/}: context data, each row with the text before it. */
    public static final class Context {

        /** The directory {@code ROOT/wikipedia/5-context/}. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/wikipedia/5-context/}
         */
        Context(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the context data of a strategy and a purpose.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/wikipedia/5-context/strategy1-train.tsv}; for strategy 3,
         *         {@code strategy3-train.tsv} and so on
         * @throws IllegalArgumentException if the strategy is 2 or 3 and the purpose is evaluation
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** The directory {@code 6-hint/}: hint data, each row with a hint at the head. */
    public static final class Hint {

        /** The directory {@code ROOT/wikipedia/6-hint/}. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/wikipedia/6-hint/}
         */
        Hint(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the hint data of a strategy and a purpose.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/wikipedia/6-hint/strategy1-train.tsv}; for strategy 3,
         *         {@code strategy3-train.tsv} and so on
         * @throws IllegalArgumentException if the strategy is 2 or 3 and the purpose is evaluation
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }
}
