package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.DatasetSource;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.HfDatasetSource;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.LocalDatasetSource;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.MakeChunks;
import com.github.oogasawa.slmime.dataprocessing.prod.selectpages.SelectPages;
import java.nio.file.Path;
import java.util.List;

/**
 * FineWeb-2 pages: {@code select} is {@code fineweb/select_pages.py} and {@code chunks} is
 * {@code fineweb/make_chunks.py}.
 */
public final class SelectPagesOp implements Operation {

    @Override
    public String name() {
        return "select-pages";
    }

    @Override
    public String usage() {
        return "select [TARGET]  (reads sim/pairs, newfw and ~/works/kana-kanji-ime/{run_u1/pairs,run_u12/clean2}; "
                + "writes select_P.json and select_pages.tsv in the current directory) | "
                + "chunks OUT_DIR [--revision main] [--row-groups-per-file 3] [--seed 1] [--run-length 10] "
                + "[--chunk-sentences 450] [--target-sentences 3300000] [--max-files N] [--first-chunk N] "
                + "[--exclude DIR] [--local-dir DIR --local-commit SHA]";
    }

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

    private static int select(String[] args) throws Exception {
        int target = args.length > 0 ? Integer.parseInt(args[0]) : 650;
        Path home = Path.of(System.getProperty("user.home"));
        Path base = home.resolve("works/kana-kanji-ime");
        new SelectPages(Path.of("sim/pairs"), Path.of("newfw"),
                List.of(base.resolve("run_u1/pairs"), base.resolve("run_u12/clean2")), Path.of(""), System.out)
                .run(target);
        return 0;
    }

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
}
