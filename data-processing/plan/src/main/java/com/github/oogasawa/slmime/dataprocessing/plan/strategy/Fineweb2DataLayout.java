package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;

import java.nio.file.Path;
import java.util.Locale;

/**
 * The places of the data sets of origin FineWeb-2 ({@code jpn_Jpan}), as a tree of directories;
 * nothing else decides them. Each field is a directory of the tree, and each method returns the path of a file in it.
 * <pre>
 * ROOT/fineweb2/                             Fineweb2DataLayout
 * ├── 1-original/                            original
 * │   └── all.parquet                        original.allParquet()
 * ├── 2-pair-intermediate/                   pairIntermediate
 * │   └── fw_0000000.tsv …                   pairIntermediate.chunk(0)
 * ├── 3-bunsetsu/                            bunsetsu
 * │   └── strategy2-fw_0000000_pairs.tsv …   bunsetsu.chunk(STRATEGY2, 0)
 * ├── 4-dict-fixed-bunsetsu/                 dictFixedBunsetsu
 * │   ├── strategy2-fw_0000000_pairs.tsv …   dictFixedBunsetsu.chunk(STRATEGY2, 0)
 * │   ├── strategy2-changes.tsv              dictFixedBunsetsu.changes(STRATEGY2)
 * │   └── strategy2-eval.tsv                 dictFixedBunsetsu.file(STRATEGY2, EVAL), test-B
 * ├── 5-context/                             context
 * │   └── strategy2-eval.tsv                 context.file(STRATEGY2, EVAL), test-B
 * └── 6-hint/                                hint
 *     └── strategy2-eval.tsv                 hint.file(STRATEGY2, EVAL), test-B
 * </pre>
 *
 * <p>Only strategy 2 uses FineWeb-2, so only strategy 2 has files here. The training data and the training-loss
 * data of strategy 2 are made from Wikipedia and FineWeb-2 together, so they are not here: {@link Strategy2DataLayout}
 * places them in {@code ROOT/strategy2/}.</p>
 */
public final class Fineweb2DataLayout {

    /** The root used when none is given: {@code ~/kkime_termdict}, on 192.168.5.13 and 192.168.5.22. */
    public static final Path DEFAULT_ROOT = Path.of(System.getProperty("user.home"), "kkime_termdict");

    /** {@code ROOT/fineweb2/}. */
    public final Path dir;

    /** {@code ROOT/fineweb2/1-original/}. */
    public final Original original;

    /** {@code ROOT/fineweb2/2-pair-intermediate/}. */
    public final PairIntermediate pairIntermediate;

    /** {@code ROOT/fineweb2/3-bunsetsu/}. */
    public final Bunsetsu bunsetsu;

    /** {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/}. */
    public final DictFixedBunsetsu dictFixedBunsetsu;

    /** {@code ROOT/fineweb2/5-context/}. */
    public final Context context;

    /** {@code ROOT/fineweb2/6-hint/}. */
    public final Hint hint;

    /**
     * Creates the tree of the data sets of FineWeb-2 under {@link #DEFAULT_ROOT}.
     */
    public Fineweb2DataLayout() {
        this(DEFAULT_ROOT);
    }

    /**
     * Creates the tree of the data sets of FineWeb-2 under a root.
     *
     * @param root the directory that has {@code fineweb2/} in it
     */
    public Fineweb2DataLayout(Path root) {
        this.dir = root.resolve("fineweb2");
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
     * @return {@code fw_0000010} for 10
     */
    private static String chunkName(int chunk) {
        return String.format(Locale.ROOT, "fw_%07d", chunk);
    }

    /**
     * Returns the name of the file of a strategy and a purpose.
     *
     * @param strategy the strategy
     * @param purpose  the purpose
     * @return {@code strategy2-train.tsv} and so on
     */
    private static String fileName(Strategy strategy, Purpose purpose) {
        return strategy.fileName + "-" + purpose.name().toLowerCase(Locale.ROOT) + ".tsv";
    }

    /**
     * Returns the name of the bunsetsu data file of a chunk.
     *
     * @param strategy the strategy
     * @param chunk    the number of the chunk
     * @return {@code strategy2-fw_0000010_pairs.tsv} for strategy 2 and 10
     */
    private static String pairsName(Strategy strategy, int chunk) {
        return strategy.fileName + "-" + chunkName(chunk) + "_pairs.tsv";
    }

    /** {@code 1-original/}: the original data. */
    public static final class Original {

        /** The directory of this form. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/fineweb2/1-original/}
         */
        Original(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the original data.
         *
         * @return {@code ROOT/fineweb2/1-original/all.parquet}, FineWeb-2 {@code jpn_Jpan}
         */
        public Path allParquet() {
            return dir.resolve("all.parquet");
        }
    }

    /** {@code 2-pair-intermediate/}: hiragana-kanji pair intermediate data, cut into chunks the same for every strategy. */
    public static final class PairIntermediate {

        /** The directory of this form. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/fineweb2/2-pair-intermediate/}
         */
        PairIntermediate(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of a chunk.
         *
         * @param chunk the number of the chunk
         * @return {@code ROOT/fineweb2/2-pair-intermediate/fw_0000010.tsv} for 10
         */
        public Path chunk(int chunk) {
            return dir.resolve(chunkName(chunk) + ".tsv");
        }

        /**
         * Returns the path of the data of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/fineweb2/2-pair-intermediate/strategy2-train.tsv}
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** {@code 3-bunsetsu/}: bunsetsu data, what the language model of a strategy wrote. */
    public static final class Bunsetsu {

        /** The directory of this form. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/fineweb2/3-bunsetsu/}
         */
        Bunsetsu(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the bunsetsu data of a chunk.
         *
         * @param strategy the strategy
         * @param chunk    the number of the chunk
         * @return {@code ROOT/fineweb2/3-bunsetsu/strategy2-fw_0000010_pairs.tsv} for 10
         */
        public Path chunk(Strategy strategy, int chunk) {
            return dir.resolve(pairsName(strategy, chunk));
        }

        /**
         * Returns the path of the data of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/fineweb2/3-bunsetsu/strategy2-train.tsv}
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** {@code 4-dict-fixed-bunsetsu/}: bunsetsu data with the readings fixed with the dictionary. */
    public static final class DictFixedBunsetsu {

        /** The directory of this form. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/}
         */
        DictFixedBunsetsu(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the bunsetsu data of a chunk.
         *
         * @param strategy the strategy
         * @param chunk    the number of the chunk
         * @return {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-fw_0000010_pairs.tsv} for 10
         */
        public Path chunk(Strategy strategy, int chunk) {
            return dir.resolve(pairsName(strategy, chunk));
        }

        /**
         * Returns the path of the record of the readings the dictionary fixed.
         *
         * @param strategy the strategy
         * @return {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-changes.tsv}
         */
        public Path changes(Strategy strategy) {
            return dir.resolve(strategy.fileName + "-changes.tsv");
        }

        /**
         * Returns the path of the data of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/fineweb2/4-dict-fixed-bunsetsu/strategy2-eval.tsv}
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** {@code 5-context/}: context data, each row with the text before it. */
    public static final class Context {

        /** The directory of this form. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/fineweb2/5-context/}
         */
        Context(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the data of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/fineweb2/5-context/strategy2-train.tsv}
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }

    /** {@code 6-hint/}: hint data, each row with a hint at the head. */
    public static final class Hint {

        /** The directory of this form. */
        public final Path dir;

        /**
         * Names the directory; it is not created.
         *
         * @param dir {@code ROOT/fineweb2/6-hint/}
         */
        Hint(Path dir) {
            this.dir = dir;
        }

        /**
         * Returns the path of the data of a strategy and a purpose, put together.
         *
         * @param strategy the strategy
         * @param purpose  the purpose
         * @return {@code ROOT/fineweb2/6-hint/strategy2-train.tsv}
         */
        public Path file(Strategy strategy, Purpose purpose) {
            return dir.resolve(fileName(strategy, purpose));
        }
    }
}
