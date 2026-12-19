package com.github.oogasawa.slmime.dataprocessing.testa;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Where the data sets are: the directory structure of a run, and the data sets that already exist.
 *
 * <p>A data set is named by its three axes: origin ({@link Origin}), purpose ({@link Purpose}) and form
 * ({@link Form}). In a run, each data set has one directory under the root:</p>
 * <pre>
 * ROOT/
 *   wikipedia/                     origin
 *     2-pair-intermediate/         form, before the data are divided by purpose
 *     eval/                        purpose
 *       3-bunsetsu/                form
 *       4-dict-fixed-bunsetsu/
 *     train/ ...  valid/ ...
 *   fineweb2/ ...
 *   benchmark/
 *     wikipedia-5M_test-A.tsv
 *     wikipedia-5M_test-B.tsv
 * </pre>
 *
 * <p>{@link #EXISTING} and {@link #BENCHMARKS} list the data sets made before this layout, at the places they are now.
 * Only places that were checked are listed: each count was taken from the files themselves on 2026-12-17.</p>
 */
public final class DataLayout {

    /** Axis "form" of the data sets, (1) to (6); {@link #dirName} is the directory of the form. */
    public enum Form {
        RAW("1-raw"),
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

    public static final String TEST_A = "wikipedia-5M_test-A.tsv";

    public static final String TEST_B = "wikipedia-5M_test-B.tsv";

    private final Path root;

    public DataLayout(Path root) {
        this.root = root;
    }

    public Path root() {
        return root;
    }

    /** The directory of an origin: {@code ROOT/wikipedia}, {@code ROOT/fineweb2}. */
    public Path dir(Origin origin) {
        return root.resolve(dirName(origin));
    }

    /** The directory of a form before the data are divided by purpose: {@code ROOT/wikipedia/2-pair-intermediate}. */
    public Path dir(Origin origin, Form form) {
        return dir(origin).resolve(form.dirName);
    }

    /** The directory of a form of one purpose: {@code ROOT/wikipedia/eval/3-bunsetsu}. */
    public Path dir(Origin origin, Purpose purpose, Form form) {
        return dir(origin).resolve(dirName(purpose)).resolve(form.dirName);
    }

    /** The directory of the benchmark files: {@code ROOT/benchmark}. */
    public Path benchmarks() {
        return root.resolve("benchmark");
    }

    public Path testA() {
        return benchmarks().resolve(TEST_A);
    }

    public Path testB() {
        return benchmarks().resolve(TEST_B);
    }

    public static String dirName(Origin origin) {
        return switch (origin) {
            case WIKIPEDIA -> "wikipedia";
            case FINEWEB2 -> "fineweb2";
        };
    }

    public static String dirName(Purpose purpose) {
        return purpose.name().toLowerCase(Locale.ROOT);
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
                    Origin.WIKIPEDIA, null, Form.RAW, 1,
                    "the dump jawiki-20260701-pages-articles.xml.bz2, md5 47a1bdd67666e2554e9012919bc5ed4a"),
            new Location("192.168.5.22", "~/kkime_termdict/jawiki-latest-pages-articles.xml.bz2",
                    Origin.WIKIPEDIA, null, Form.RAW, 1, "the same dump as on 192.168.5.13"),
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
