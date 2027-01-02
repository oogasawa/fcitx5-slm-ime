package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.readingeffect.EffectTables;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The command {@code effect-tables}: makes the five tables of one benchmark, see {@link EffectTables}. */
public final class EffectTablesOp implements Operation {

    @Override
    public String name() {
        return "effect-tables";
    }

    @Override
    public String usage() {
        return "NAME GEMMA_READINGS QWEN_READINGS OUT_DIR KANJIDIC JMDICT SUDACHI_DICT [WORKERS]";
    }

    @Override
    public int run(String[] args) throws Exception {
        if (args.length != 7 && args.length != 8) {
            System.err.println("usage: " + name() + " " + usage());
            return 2;
        }
        int workers = args.length == 8 ? Integer.parseInt(args[7]) : 8;
        EffectTables.make(args[0], Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), Path.of(args[4]),
                Path.of(args[5]), Path.of(args[6]), workers);
        return 0;
    }
}
