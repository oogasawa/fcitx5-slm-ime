package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.readingeffect.Differences;
import com.github.oogasawa.slmime.dataprocessing.prod.readingeffect.Sample;
import com.github.oogasawa.slmime.dataprocessing.prod.readingeffect.Score;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * The commands that measure the tables of {@code effect-tables}: {@code effect-differs}, {@code effect-sample},
 * {@code effect-judge} and {@code effect-score}; see {@link Differences}, {@link Sample} and {@link Score}.
 */
public final class EffectCountOp implements Operation {

    private final String name;

    EffectCountOp(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String usage() {
        return switch (name) {
            case "effect-differs" -> "TABLE...";
            case "effect-sample" -> "TABLES_DIR OUT_DIR SEED SENTENCES BENCHMARK...";
            case "effect-judge" -> "SAMPLE_DIR ANSWERS...";
            default -> "600-sentences.tsv CHANGES_OUT";
        };
    }

    @Override
    public int run(String[] args) throws Exception {
        int least = switch (name) {
            case "effect-differs" -> 1;
            case "effect-sample" -> 5;
            default -> 2;
        };
        if (args.length < least) {
            System.err.println("usage: " + name + " " + usage());
            return 2;
        }
        List<Path> paths = Arrays.stream(args).map(Path::of).toList();
        switch (name) {
            case "effect-differs" -> Differences.print(paths);
            case "effect-sample" -> Sample.draw(paths.get(0), paths.get(1), Long.parseLong(args[2]),
                    Integer.parseInt(args[3]), Arrays.asList(args).subList(4, args.length));
            case "effect-judge" -> Sample.judge(paths.get(0), paths.subList(1, paths.size()));
            default -> Score.print(paths.get(0), paths.get(1));
        }
        return 0;
    }
}
