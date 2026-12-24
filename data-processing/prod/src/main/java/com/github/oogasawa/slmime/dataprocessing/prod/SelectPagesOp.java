package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.DatasetSource;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.HfDatasetSource;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.LocalDatasetSource;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.MakeChunks;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.SelectPages;
import java.nio.file.Path;
import java.util.List;

/**
 * FineWeb-2 pages: {@code select} is {@code fineweb/select_pages.py} (see {@link SelectPages}) and {@code chunks} is
 * {@code fineweb/make_chunks.py} (see {@link MakeChunks}).
 */
public final class SelectPagesOp implements Operation {
    /** Creates the operation; it keeps no state. */
    public SelectPagesOp() {
    }

    /**
     * Parses the options of {@code chunks} and writes the chunk files, reading the dataset from a local directory when
     * {@code --local-dir} is given and from Hugging Face otherwise.
     *
     * @param args {@code OUT_DIR} and the options of {@link #usage()}, as {@code --name=value} or {@code --name value}
     * @return 0 on success, 2 (with a message on standard error) when the arguments are wrong
     * @throws NumberFormatException when a numeric option is not an integer
     * @throws Exception             when the dataset cannot be read or a chunk cannot be written
     */
    private static int chunks(String[] args) throws Exception {
        MakeChunks.Config cfg = new MakeChunks.Config();
        String localDir = null;
        String localCommit = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--")) {
                if (cfg.outDir != null) {
                    System.err.println("unexpected argument: " + a);
                    return 2;
                }
                cfg.outDir = Path.of(a);
                continue;
            }
            String key = a;
            String value = null;
            int eq = a.indexOf('=');
            if (eq > 0) {
                key = a.substring(0, eq);
                value = a.substring(eq + 1);
            } else if (i + 1 < args.length) {
                value = args[++i];
            }
            if (value == null) {
                System.err.println("missing value for " + key);
                return 2;
            }
            switch (key) {
                case "--revision" -> cfg.revision = value;
                case "--row-groups-per-file" -> cfg.rowGroupsPerFile = Integer.parseInt(value);
                case "--seed" -> cfg.seed = Long.parseLong(value);
                case "--run-length" -> cfg.runLength = Integer.parseInt(value);
                case "--chunk-sentences" -> cfg.chunkSentences = Integer.parseInt(value);
                case "--target-sentences" -> cfg.targetSentences = Long.parseLong(value);
                case "--max-files" -> cfg.maxFiles = Integer.parseInt(value);
                case "--first-chunk" -> cfg.firstChunk = Integer.parseInt(value);
                case "--exclude" -> cfg.exclude = Path.of(value);
                case "--local-dir" -> localDir = value;
                case "--local-commit" -> localCommit = value;
                default -> {
                    System.err.println("unknown option: " + key);
                    return 2;
                }
            }
        }
        if (cfg.outDir == null) {
            System.err.println("OUT_DIR is required");
            return 2;
        }
        DatasetSource source = localDir != null
                ? new LocalDatasetSource(Path.of(localDir), localCommit == null ? "local" : localCommit)
                : new HfDatasetSource(MakeChunks.REPO_ID, MakeChunks.DATA_DIR);
        new MakeChunks(cfg, source, System.out, System.err).run();
        return 0;
    }

    @Override
    public String name() {
        return "select-pages";
    }

    /**
     * Runs {@code select} or {@code chunks}.
     *
     * @param args the sub-command followed by its arguments
     * @return 0 on success, 2 when no or an unknown sub-command is given, or the arguments of {@code chunks} are wrong
     * @throws Exception when the sub-command fails
     */
    @Override
    public int run(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: select-pages " + usage());
            return 2;
        }
        String[] rest = java.util.Arrays.copyOfRange(args, 1, args.length);
        switch (args[0]) {
            case "select":
                return select(rest);
            case "chunks":
                return chunks(rest);
            default:
                System.err.println("usage: select-pages " + usage());
                return 2;
        }
    }

    /**
     * Selects the pages from the files at the fixed places of {@link #usage()} and writes {@code select_P.json} and
     * {@code select_pages.tsv} in the current directory. The target, the number of rows that each band of reading
     * length is expected to have, is 650 by default.
     * Chosen by hand; no measurement is recorded.
     *
     * @param args {@code [TARGET]}
     * @return 0
     * @throws NumberFormatException when {@code TARGET} is not an integer
     * @throws Exception             when a file cannot be read or written
     */
    private static int select(String[] args) throws Exception {
        int target = args.length > 0 ? Integer.parseInt(args[0]) : 650;
        Path home = Path.of(System.getProperty("user.home"));
        Path base = home.resolve("works/kana-kanji-ime");
        new SelectPages(Path.of("sim/pairs"), Path.of("newfw"),
                List.of(base.resolve("run_u1/pairs"), base.resolve("run_u12/clean2")), Path.of(""), System.out)
                .run(target);
        return 0;
    }

    @Override
    public String usage() {
        return "select [TARGET]  (reads sim/pairs, newfw and ~/works/kana-kanji-ime/{run_u1/pairs,run_u12/clean2}; "
                + "writes select_P.json and select_pages.tsv in the current directory) | "
                + "chunks OUT_DIR [--revision main] [--row-groups-per-file 3] [--seed 1] [--run-length 10] "
                + "[--chunk-sentences 450] [--target-sentences 3300000] [--max-files N] [--first-chunk N] "
                + "[--exclude DIR] [--local-dir DIR --local-commit SHA]";
    }
}
