package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.engineeval.EngineEvaluation;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs {@link EngineEvaluation} from the command line. Three forms:
 * <ul>
 * <li>{@code engine --system NAME --weights W --tokenizer T --conversion-dump BIN --benchmark NAME --source FILE
 * --out-dir DIR [--count N | --per-band N] [--max-source-len N] [--shards K]}</li>
 * <li>{@code external --system mozc|anthy --benchmark NAME --source FILE --out-dir DIR [--count N | --per-band N]
 * [--max-source-len N]}</li>
 * <li>{@code combine OUT.tsv TABLE.tsv...} writes the tables one under the other with one header</li>
 * </ul>
 * The count is 300 by default; 0 means all rows. The shards are 8 by default.
 */
public final class EvaluateEngineOp implements Operation {
    @Override
    public String name() {
        return "evaluate-engine";
    }

    @Override
    public int run(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("usage: " + usage());
        }
        if (args[0].equals("combine")) {
            List<Path> tables = new ArrayList<>();
            for (int i = 2; i < args.length; i++) {
                tables.add(Path.of(args[i]));
            }
            EngineEvaluation.combine(tables, Path.of(args[1]));
            return 0;
        }
        String system = null;
        String weights = null;
        String tokenizer = null;
        String dump = null;
        String benchmark = null;
        String source = null;
        String outDir = null;
        int count = 300;
        long maxSourceLen = -1;
        int shards = 8;
        int perBand = 0;
        if (args.length % 2 == 0) {
            return usageError("expected one argument: " + args[args.length - 1]);
        }
        for (int i = 1; i + 1 < args.length; i += 2) {
            String value = args[i + 1];
            switch (args[i]) {
                case "--system" -> system = value;
                case "--weights" -> weights = value;
                case "--tokenizer" -> tokenizer = value;
                case "--conversion-dump" -> dump = value;
                case "--benchmark" -> benchmark = value;
                case "--source" -> source = value;
                case "--out-dir" -> outDir = value;
                case "--count" -> count = Integer.parseInt(value);
                case "--max-source-len" -> maxSourceLen = Long.parseLong(value);
                case "--per-band" -> perBand = Integer.parseInt(value);
                case "--shards" -> shards = Integer.parseInt(value);
                default -> throw new IllegalArgumentException("unrecognized argument: " + args[i]);
            }
        }
        if (system == null || benchmark == null || source == null || outDir == null) {
            throw new IllegalArgumentException("usage: " + usage());
        }
        if (args[0].equals("engine")) {
            if (weights == null || tokenizer == null || dump == null) {
                throw new IllegalArgumentException("usage: " + usage());
            }
            EngineEvaluation evaluation = new EngineEvaluation(Path.of(outDir), Path.of(dump), shards);
            evaluation.setPerBand(perBand);
            evaluation.evaluateEngine(system, Path.of(weights),
                    Path.of(tokenizer), benchmark, Path.of(source), count, maxSourceLen);
        } else if (args[0].equals("external")) {
            EngineEvaluation evaluation = new EngineEvaluation(Path.of(outDir), Path.of("-"), shards);
            evaluation.setPerBand(perBand);
            evaluation.evaluateExternal(system, benchmark, Path.of(source), count, maxSourceLen);
        } else {
            throw new IllegalArgumentException("usage: " + usage());
        }
        return 0;
    }

    @Override
    public String usage() {
        return "engine|external|combine ...  converts a benchmark test file with the engine, Mozc or Anthy and"
                + " writes the metrics table (see the Javadoc of EvaluateEngineOp)";
    }

    /**
     * Prints the usage and the message on the standard error.
     *
     * @param message what is wrong with the arguments
     * @return 2
     */
    private int usageError(String message) {
        System.err.println("usage: evaluate-engine " + usage());
        System.err.println("evaluate-engine: error: " + message);
        return 2;
    }
}
