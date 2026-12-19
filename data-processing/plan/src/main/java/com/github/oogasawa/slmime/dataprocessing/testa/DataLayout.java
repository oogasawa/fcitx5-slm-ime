package com.github.oogasawa.slmime.dataprocessing.testa;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * The names and places of the data sets; the only place where they are decided. See the document
 * "データの名前と置き場所を決めるクラス DataLayout" ({@code SlmImeDataLayout_261219_oo01}).
 *
 * <p>There is one layout for each origin, {@link WikipediaDataLayout} and {@link Fineweb2DataLayout}. The form
 * ({@link Form}) names the directory, and the strategy ({@link Strategy}) and the purpose ({@link Purpose}) name the
 * file:</p>
 * <pre>
 * ROOT/wikipedia/
 *   1-original/              all.xml.bz2
 *   2-pair-intermediate/     wiki_0000000.tsv ...                       strategy1-train.tsv ... strategy1-all.tsv ...
 *   3-bunsetsu/              strategy1-wiki_0000000_pairs.tsv ...       strategy1-train.tsv ...
 *   4-dict-fixed-bunsetsu/   strategy1-wiki_0000000_pairs.tsv ...  strategy1-changes.tsv  strategy1-train.tsv ...
 *   5-context/               strategy1-train.tsv ...
 *   6-hint/                  strategy1-train.tsv ...
 * </pre>
 *
 * <p>{@link #EXISTING} and {@link #BENCHMARKS} list the data sets made before this layout, at the places they are now.
 * Only places that were checked are listed: each count was taken from the files themselves on 2026-12-17.</p>
 */
public abstract sealed class DataLayout permits WikipediaDataLayout, Fineweb2DataLayout {

    /** Axis "form" of the data sets, (1) to (6); {@link #dirName} is the directory of the form. */
    public enum Form {
        ORIGINAL("1-original"),
        PAIR_INTERMEDIATE("2-pair-intermediate"),
        BUNSETSU("3-bunsetsu"),
        DICT_FIXED_BUNSETSU("4-dict-fixed-bunsetsu"),
        CONTEXT("5-context"),
        HINT("6-hint");

        public final String dirName;

        Form(String dirName) {
            this.dirName = dirName;
        }
    }

    /** The name under which test-A, {@code file(STRATEGY1, DICT_FIXED_BUNSETSU, EVAL)} of Wikipedia, is published. */
    public static final String TEST_A = "wikipedia-5M_test-A.tsv";

    /** The name under which test-B is published. */
    public static final String TEST_B = "wikipedia-5M_test-B.tsv";

    private final Path root;

    DataLayout(Path root) {
        this.root = root;
    }

    /** The layout of an origin under {@code root}. */
    public static DataLayout of(Origin origin, Path root) {
        return switch (origin) {
            case WIKIPEDIA -> new WikipediaDataLayout(root);
            case FINEWEB2 -> new Fineweb2DataLayout(root);
        };
    }

    /** The directory of the origin under the root: {@code wikipedia}, {@code fineweb2}. */
    abstract String originDir();

    /** The beginning of the names of the chunks: {@code wiki_}, {@code fw_}. */
    abstract String chunkPrefix();

    /** The name of the file of the original data in {@code 1-original}. */
    abstract String originalName();

    public Path root() {
        return root;
    }

    /** The directory of a form: {@code ROOT/wikipedia/3-bunsetsu}. */
    public Path dir(Form form) {
        return root.resolve(originDir()).resolve(form.dirName);
    }

    /** The file of the original data: {@code ROOT/wikipedia/1-original/all.xml.bz2}. */
    public Path original() {
        return dir(Form.ORIGINAL).resolve(originalName());
    }

    /** The name of a chunk of pair-intermediate data: {@code wiki_0000010.tsv} for 10. */
    public String chunkName(int index) {
        return String.format(Locale.ROOT, "%s%07d.tsv", chunkPrefix(), index);
    }

    /** What begins the names of the files of a strategy: {@code strategy1-}. */
    public static String prefix(Strategy strategy) {
        return strategy.fileName + "-";
    }

    /** The name of the bunsetsu data of a chunk: {@code strategy1-wiki_0000010_pairs.tsv} for {@code wiki_0000010.tsv}. */
    public String pairsName(Strategy strategy, Path chunk) {
        return prefix(strategy) + chunk.getFileName().toString().replaceFirst("\\.tsv$", "") + "_pairs.tsv";
    }

    /** The record of the readings fixed with the dictionary: {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-changes.tsv}. */
    public Path changes(Strategy strategy) {
        return dir(Form.DICT_FIXED_BUNSETSU).resolve(prefix(strategy) + "changes.tsv");
    }

    /** The file of a strategy, form (2) to (6) and purpose: {@code ROOT/wikipedia/3-bunsetsu/strategy1-eval.tsv}. */
    public Path file(Strategy strategy, Form form, Purpose purpose) {
        if (form == Form.ORIGINAL) {
            throw new IllegalArgumentException("the original data has one file, original()");
        }
        return dir(form).resolve(prefix(strategy) + purpose.name().toLowerCase(Locale.ROOT) + ".tsv");
    }

    /**
     * A directory of chunks that already exists.
     *
     * @param host    the host, or the PVC as {@code W206 PVC namespace/name}
     * @param path    the directory on the host, or in the PVC
     * @param origin  the origin
     * @param purpose the purpose, or {@code null} if the directory has chunks of every purpose
     * @param form    the form
     * @param chunks  the number of chunk files in it
     * @param note    what else is to be known
     */
    public record Location(String host, String path, Origin origin, Purpose purpose, Form form, int chunks,
            String note) {
    }

    /** A benchmark file that already exists. */
    public record Benchmark(String host, String path, Origin origin, int rows, String sha256, String note) {
    }

    static final String PVC = "W206 PVC kkime-wiki/wiki-data";

    static final String GEMMA4_WIKI = "~/works/kana-kanji-ime/run_gemma4wiki/data/";

    static final String HELDOUT = GEMMA4_WIKI + "gemma4-wiki-ends05-dictfix/heldout/";

    public static final List<Location> EXISTING = List.of(
            new Location("192.168.5.13", "~/kkime_termdict/jawiki-latest-pages-articles.xml.bz2",
                    Origin.WIKIPEDIA, null, Form.ORIGINAL, 1,
                    "the dump jawiki-20260701-pages-articles.xml.bz2, md5 47a1bdd67666e2554e9012919bc5ed4a"),
            new Location("192.168.5.22", "~/kkime_termdict/jawiki-latest-pages-articles.xml.bz2",
                    Origin.WIKIPEDIA, null, Form.ORIGINAL, 1, "the same dump as on 192.168.5.13"),
            new Location("192.168.5.12", "~/works/fcitx5-slm-ime/data/wikipedia/wiki_input_all/",
                    Origin.WIKIPEDIA, null, Form.PAIR_INTERMEDIATE, 50_586,
                    "all chunks of the dump, 200 paragraphs each"),
            new Location(PVC, "wiki_input_all/",
                    Origin.WIKIPEDIA, null, Form.PAIR_INTERMEDIATE, 10_118,
                    "the chunks whose names end in 0 or 5; the input of the Gemma 4 pods"),
            new Location(PVC, "wiki_pairs/",
                    Origin.WIKIPEDIA, null, Form.BUNSETSU, 10_118, "written by the Gemma 4 pods"),
            new Location("192.168.5.13", GEMMA4_WIKI + "gemma4-wiki-ends05-raw/pairs/",
                    Origin.WIKIPEDIA, null, Form.BUNSETSU, 10_118, "the same files as the PVC wiki_pairs/"),
            new Location("192.168.5.13", GEMMA4_WIKI + "gemma4-wiki-ends05-dictfix/pairs/",
                    Origin.WIKIPEDIA, null, Form.DICT_FIXED_BUNSETSU, 10_118, "also changes.tsv"),
            new Location("192.168.5.13", HELDOUT + "valid/",
                    Origin.WIKIPEDIA, Purpose.VALID, Form.DICT_FIXED_BUNSETSU, 95,
                    "copies of files of gemma4-wiki-ends05-dictfix/pairs/"),
            new Location("192.168.5.13", HELDOUT + "test/",
                    Origin.WIKIPEDIA, Purpose.EVAL, Form.DICT_FIXED_BUNSETSU, 83,
                    "copies of files of gemma4-wiki-ends05-dictfix/pairs/; test-A is made of them"),
            new Location("192.168.5.13", "~/pod-train-dev-backup/work/bench/accuracyres/fw_new/newfw/",
                    Origin.FINEWEB2, Purpose.EVAL, Form.PAIR_INTERMEDIATE, 167, "also provenance.tsv"),
            new Location("192.168.5.13", HELDOUT + "fw_test_pairs/",
                    Origin.FINEWEB2, Purpose.EVAL, Form.BUNSETSU, 167, ""),
            new Location("192.168.5.13", HELDOUT + "fw_test_pairs_clean/",
                    Origin.FINEWEB2, Purpose.EVAL, Form.DICT_FIXED_BUNSETSU, 167,
                    "also changes.tsv and clean-readings.log"));

    public static final List<Benchmark> BENCHMARKS = List.of(
            new Benchmark("192.168.5.13", HELDOUT + TEST_A, Origin.WIKIPEDIA, 37_155,
                    "564f03d3c56e28a7b9eb112e84dc2b607948ee76e1189bc3fe90eae9dd6f7ded",
                    "the rows of test/ in the order of the file names; made again by TestA"),
            new Benchmark("192.168.5.13", HELDOUT + TEST_B, Origin.WIKIPEDIA, 42_418,
                    "dfd642533845449193694fa3540a209195fb70a67e4858d1a6cad988bb688842", ""));
}
