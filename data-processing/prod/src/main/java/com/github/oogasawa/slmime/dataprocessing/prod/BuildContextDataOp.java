package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata.ContextDataBuilder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Java version of {@code prep/build_dataset_g.py}: parses the command line and calls {@link ContextDataBuilder}, which
 * reads the {@code <chunk>_pairs.tsv} files of a directory and writes {@code train.tsv}, {@code valid.tsv} and
 * {@code test.tsv}. Options are given as {@code --name=value} or {@code --name value}; an option that is absent keeps
 * the default of {@link ContextDataBuilder.Options}.
 */
public final class BuildContextDataOp implements Operation {
    /** Creates the operation; it keeps no state. */
    public BuildContextDataOp() {
    }

    @Override public String name() { return "build-context-data"; }

    /**
     * Runs the operation.
     *
     * @param args see {@link #usage()}
     * @return 0 when the files were written, 2 (with a message on standard error) when the arguments are wrong
     * @throws Exception when the data cannot be read or written
     */
    @Override public int run(String[] args) throws Exception {
        ContextDataBuilder.Options o = new ContextDataBuilder.Options();
        List<String> positional = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            String value = null;
            String key = a;
            int eq = a.indexOf('=');
            if (a.startsWith("--") && eq > 0) {
                key = a.substring(0, eq);
                value = a.substring(eq + 1);
            }
            switch (key) {
                case "--valid-percent", "--test-percent", "--context-chars", "--empty-percent",
                     "--partial-end-percent", "--partial-start-percent" -> {
                    if (value == null) {
                        if (++i >= args.length) {
                            return usageError("expected one argument: " + key);
                        }
                        value = args[i];
                    }
                    int n;
                    try {
                        n = Integer.parseInt(value.trim());
                    } catch (NumberFormatException e) {
                        return usageError("argument " + key + ": invalid int value: '" + value + "'");
                    }
                    switch (key) {
                        case "--valid-percent" -> o.validPercent = n;
                        case "--test-percent" -> o.testPercent = n;
                        case "--context-chars" -> o.contextChars = n;
                        case "--empty-percent" -> o.emptyPercent = n;
                        case "--partial-end-percent" -> o.partialEndPercent = n;
                        default -> o.partialStartPercent = n;
                    }
                }
                case "--page-is-document" -> {
                    o.pageIsDocument = new ArrayList<>();
                    if (value != null) {
                        o.pageIsDocument.add(value);
                    }
                    while (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                        o.pageIsDocument.add(args[++i]);
                    }
                }
                case "--hiragana-source" -> o.hiraganaSource = true;
                default -> {
                    if (a.startsWith("--")) {
                        return usageError("unrecognized argument: " + a);
                    }
                    positional.add(a);
                }
            }
        }
        if (positional.size() != 2) {
            return usageError("expected pairs_dir and out_dir");
        }
        // the statistics lines are ASCII, so the default stdout encoding does not matter
        ContextDataBuilder.build(Path.of(positional.get(0)), Path.of(positional.get(1)), o, System.out);
        return 0;
    }

    @Override public String usage() {
        return "pairs_dir out_dir [--valid-percent N] [--test-percent N] [--context-chars N] [--empty-percent N] "
                + "[--partial-end-percent N] [--partial-start-percent N] [--page-is-document PREFIX...] "
                + "[--hiragana-source]  (reads <chunk>_pairs.tsv, writes train.tsv valid.tsv test.tsv)";
    }

    /**
     * Prints the message and then the usage on standard error.
     *
     * @param message what is wrong with the arguments
     * @return 2, the exit status of a usage error
     */
    private int usageError(String message) {
        System.err.println("build-context-data: error: " + message);
        System.err.println("usage: " + usage());
        return 2;
    }
}
