package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs;
import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitContextDataAB;
import com.github.oogasawa.slmime.dataprocessing.plan.ops.HintRows;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * The entry point of the runnable jar of the module plan: runs the parts of strategies 1, 2 and 3 that are run
 * on at022vm02 and the B200 nodes.
 *
 * <p>Commands:</p>
 * <ul>
 *   <li>{@code strategy2-data ROOT TEST_A TEST_B}: steps 6 and 7 of strategy 2 on the dictionary-fixed bunsetsu
 *       data that is already under {@code ROOT} ({@link Strategy2#runFromDictFixed}).</li>
 *   <li>{@code strategy2-context ROOT TEST_A TEST_B}: step 7 of strategy 2 on the training data and the
 *       training-loss data that step 6 already wrote under {@code ROOT} ({@link Strategy2#runStep7}).</li>
 *   <li>{@code strategy2-train ROOT}: step 8 of strategy 2 on the context data under {@code ROOT}.</li>
 *   <li>{@code strategy2-hint ROOT}: puts dictionary hints in the context data under {@code ROOT}
 *       ({@link Strategy2#hintData}).</li>
 *   <li>{@code strategy2-v4-train ROOT}: step 8 of strategy 2 on the hint data under {@code ROOT}.</li>
 *   <li>{@code strategy3-pairs ROOT URL=MODEL=WORKERS[,...]}, {@code strategy3-dict ROOT},
 *       {@code strategy3-data ROOT TEST_A TEST_B}, {@code strategy3-train ROOT}, {@code strategy3-eval ROOT}: steps 1 and 2, step 3,
 *       steps 4 and 5, step 6 and steps 7 and 8 of strategy 3 ({@link Strategy3}).</li>
 *   <li>{@code strategy3-train-h200 ROOT}: step 6 of strategy 3 on h200-01 ({@link Strategy3#runTrainH200}).</li>
 *   <li>{@code strategy3-hint ROOT}: puts dictionary hints in the context data of strategy 3
 *       ({@link Strategy3#hintData}).</li>
 *   <li>{@code strategy3-v4-train-h200 ROOT}: trains {@code strategy3-v4} on that data on h200-01
 *       ({@link Strategy3#runTrainHintH200}).</li>
 *   <li>{@code hint-strategy3-v4 ROOT CONVERSION_DUMP}: measures {@code strategy2-v4} and {@code strategy3-v4} with
 *       and without hints ({@link HintCompatibility}).</li>
 *   <li>{@code strategy1-hint ROOT}: puts dictionary hints in the data of {@code strategy1-v2} under
 *       {@code ROOT/strategy1} ({@link Strategy1Hint#hintData}).</li>
 *   <li>{@code strategy1-v4-train ROOT TRAIN_DIR}: trains {@code strategy1-v4} on the hint data with
 *       {@code train.py} of {@code TRAIN_DIR} ({@link Strategy1Hint#train}).</li>
 *   <li>{@code strategy1-train ROOT}: step 8 of strategy 1 on the context data under {@code ROOT}.</li>
 *   <li>{@code hint-compat ROOT CONVERSION_DUMP}, {@code hint-most ROOT CONVERSION_DUMP}: how dictionary hints change
 *       the conversions of the engine of version 4 ({@link HintCompatibility}).</li>
 *   <li>{@code hint-v4 ROOT CONVERSION_DUMP}: measures {@code strategy1-v4}, trained with hints, against the
 *       earlier run of {@code strategy1-v2} ({@link HintCompatibility}).</li>
 *   <li>{@code zenzai-local-build WORK}, {@code zenzai-local-check WORK ITEMS PREVIOUS}, {@code zenzai-inputs ROOT IN_DIR},
 *       {@code zenzai-local-run WORK IN_DIR}, {@code zenzai-local-collect WORK IN_DIR OUT_DIR}: build, check and run
 *       Zenzai on this machine and collect its output ({@link Strategy2#zenzaiLocalBuild}).</li>
 *   <li>{@code zenzai-score ROOT}, {@code zenz-score ROOT}: score the output of Zenzai, or of zenz alone, and write
 *       the table of step 10 of strategy 2 ({@link Strategy2#step10Zenzai}, {@link Strategy2#step10Zenz}).</li>
 *   <li>{@code help}: prints the commands.</li>
 * </ul>
 */
public final class StrategyMain {

    /** No instance is made; every method is static. */
    private StrategyMain() {
    }

    /**
     * Runs one command.
     *
     * @param args the command and its arguments
     * @throws IOException          if a step fails to read or write its data, or a job fails
     * @throws InterruptedException if a step is interrupted
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        int status = run(args, System.out);
        if (status != 0) {
            System.exit(status);
        }
    }

    /**
     * Counts the lines of a file.
     *
     * @param file the file
     * @return the number of lines
     * @throws IOException if the file cannot be read
     */
    private static long rows(Path file) throws IOException {
        try (Stream<String> lines = Files.lines(file)) {
            return lines.count();
        }
    }

    /**
     * Runs one command.
     *
     * @param args the command and its arguments
     * @param out  where the results and the usage are printed
     * @return the exit status: 0 on success and for {@code help}; 1 when the build or the run of Zenzai failed or
     *         the check found items that differ; 2 on an unknown command or a wrong number of arguments; for
     *         {@code hint-compat}, {@code hint-most} and {@code hint-v4} the status of {@link HintCompatibility#run}
     * @throws IOException          if a step fails to read or write its data, or a job fails
     * @throws InterruptedException if a step is interrupted
     */
    public static int run(String[] args, PrintStream out) throws IOException, InterruptedException {
        String command = args.length == 0 ? "help" : args[0];
        if ((command.equals("strategy2-data") || command.equals("strategy2-context")) && args.length == 4) {
            SplitContextDataAB context = command.equals("strategy2-data")
                    ? Strategy2.runFromDictFixed(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]), false)
                    : Strategy2.runStep7(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
            out.println("training data: " + context.training() + " rows=" + rows(context.training()));
            out.println("training-loss data: " + context.trainingLoss() + " rows=" + rows(context.trainingLoss()));
            out.println("test-B context data: " + context.benchmarkTestB() + " rows="
                    + rows(context.benchmarkTestB()));
            return 0;
        }
        if (command.equals("strategy2-train") && args.length == 2) {
            Strategy2DataLayout layout = new Strategy2DataLayout(Path.of(args[1]));
            Checkpoint best = Strategy2.TRAINING_JOB.submitAndWait(layout.context(Purpose.TRAIN),
                    layout.context(Purpose.VALID));
            out.println("best checkpoint: " + best.file());
            return 0;
        }
        if (command.equals("strategy2-hint") && args.length == 2) {
            List<HintRows.Counts> counts = Strategy2.hintData(new Strategy2DataLayout(Path.of(args[1])));
            String[] names = {"training", "training-loss", "test-A", "test-B"};
            for (int i = 0; i < names.length; i++) {
                out.println(names[i] + ": rows=" + counts.get(i).rows() + " hinted=" + counts.get(i).hintedRows());
            }
            return 0;
        }
        if (command.equals("hint-compat") || command.equals("hint-most") || command.equals("hint-v4")
                || command.equals("hint-strategy3-v4")) {
            return HintCompatibility.run(args, out);
        }
        if (command.equals("strategy2-v4-train") && args.length == 2) {
            Checkpoint best = Strategy2.step8Hint(new Strategy2DataLayout(Path.of(args[1])));
            out.println("best checkpoint: " + best.file());
            return 0;
        }
        if (command.equals("strategy1-hint") && args.length == 2) {
            List<HintRows.Counts> counts = Strategy1Hint.hintData(Path.of(args[1]));
            String[] names = {"training", "training-loss"};
            for (int i = 0; i < names.length; i++) {
                out.println(names[i] + ": rows=" + counts.get(i).rows() + " hinted=" + counts.get(i).hintedRows());
            }
            return 0;
        }
        if (command.equals("strategy1-v4-train") && args.length == 3) {
            Checkpoint best = Strategy1Hint.train(Path.of(args[1]), Path.of(args[2]));
            out.println("best checkpoint: " + best.file());
            return 0;
        }
        if (command.equals("strategy1-train") && args.length == 2) {
            WikipediaDataLayout wiki = new WikipediaDataLayout(Path.of(args[1]));
            Checkpoint best = Strategy1.TRAINING_JOB.submitAndWait(wiki.context.file(Strategy.STRATEGY1, Purpose.TRAIN),
                    wiki.context.file(Strategy.STRATEGY1, Purpose.VALID));
            out.println("best checkpoint: " + best.file());
            return 0;
        }
        if (command.equals("strategy3-pairs") && args.length == 3) {
            List<MakePairs.Endpoint> endpoints =
                    Arrays.stream(args[2].split(",")).map(MakePairs.Endpoint::parse).toList();
            out.println("bunsetsu chunks: " + Strategy3.runPairs(Path.of(args[1]), endpoints).chunks().size());
            return 0;
        }
        if (command.equals("strategy3-dict") && args.length == 2) {
            out.println("dictionary-fixed chunks: " + Strategy3.runDict(Path.of(args[1])).chunks().size());
            return 0;
        }
        if (command.equals("strategy3-data") && args.length == 4) {
            SplitContextDataAB context = Strategy3.runData(Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
            out.println("training data: " + context.training() + " rows=" + rows(context.training()));
            out.println("training-loss data: " + context.trainingLoss() + " rows=" + rows(context.trainingLoss()));
            return 0;
        }
        if (command.equals("strategy3-train") && args.length == 2) {
            out.println("best checkpoint: " + Strategy3.runTrain(Path.of(args[1])).file());
            return 0;
        }
        if (command.equals("strategy3-train-h200") && args.length == 2) {
            out.println("best checkpoint: " + Strategy3.runTrainH200(Path.of(args[1])).file());
            return 0;
        }
        if (command.equals("strategy3-hint") && args.length == 2) {
            List<HintRows.Counts> counts = Strategy3.hintData(Path.of(args[1]));
            String[] names = {"training", "training-loss"};
            for (int i = 0; i < names.length; i++) {
                out.println(names[i] + ": rows=" + counts.get(i).rows() + " hinted=" + counts.get(i).hintedRows());
            }
            return 0;
        }
        if (command.equals("strategy3-v4-train-h200") && args.length == 2) {
            out.println("best checkpoint: " + Strategy3.runTrainHintH200(Path.of(args[1])).file());
            return 0;
        }
        if (command.equals("strategy3-eval") && args.length == 2) {
            out.println("accuracy table: " + Strategy3.runEvaluate(Path.of(args[1])).file());
            return 0;
        }
        if (command.equals("zenzai-local-build") && args.length == 2) {
            int status = Strategy2.zenzaiLocalBuild(Path.of(args[1]));
            out.println("build ended with status " + status + " (log: " + args[1] + "/build.log)");
            return status == 0 ? 0 : 1;
        }
        if (command.equals("zenzai-local-check") && args.length == 4) {
            List<Integer> differ = Strategy2.zenzaiCheck(Strategy2.zenzaiLocalHost(Path.of(args[1])),
                    Path.of(args[2]), Path.of(args[3]), 100);
            out.println("items that differ from the earlier output: " + differ.size() + " " + differ);
            return differ.isEmpty() ? 0 : 1;
        }
        if (command.equals("zenzai-inputs") && args.length == 3) {
            Strategy2DataLayout layout = new Strategy2DataLayout(Path.of(args[1]));
            Path strategy2 = layout.evaluationDir().resolve("strategy2");
            for (String benchmark : List.of("test-A", "test-B")) {
                out.println(benchmark + " rows="
                        + Strategy2.zenzaiWriteInputs(strategy2.resolve("strategy2-v2__" + benchmark
                                + ".full.selected.tsv"), benchmark, Path.of(args[2])));
            }
            return 0;
        }
        if (command.equals("zenzai-local-run") && args.length == 3) {
            int status = Strategy2.zenzaiLocalRun(Path.of(args[1]), Path.of(args[2]));
            out.println("run ended with status " + status + " (log: " + args[1] + "/run.log)");
            return status == 0 ? 0 : 1;
        }
        if (command.equals("zenzai-local-collect") && args.length == 4) {
            out.println("crashed rows: " + Strategy2.zenzaiCollect(Strategy2.zenzaiLocalHost(Path.of(args[1])),
                    Path.of(args[2]), Path.of(args[3])));
            return 0;
        }
        if (command.equals("zenzai-score") && args.length == 2) {
            out.println("table: " + new Strategy2(new Strategy2DataLayout(Path.of(args[1]))).step10Zenzai().file());
            return 0;
        }
        if (command.equals("zenz-score") && args.length == 2) {
            out.println("table: " + new Strategy2(new Strategy2DataLayout(Path.of(args[1]))).step10Zenz().file());
            return 0;
        }
        out.println("Usage:");
        out.println("  strategy2-data ROOT TEST_A TEST_B                 steps 6 and 7 of strategy 2");
        out.println("  strategy2-context ROOT TEST_A TEST_B              step 7 of strategy 2 on step 6 output");
        out.println("  strategy2-train ROOT                              step 8 of strategy 2 (" + Strategy2.RUN_NAME
                + ")");
        out.println("  strategy2-hint ROOT                               dictionary hints in the context data");
        out.println("  hint-compat|hint-most|hint-v4 ROOT CONVERSION_DUMP how hints change the engine of version 4 (plan 070)");
        out.println("  strategy2-v4-train ROOT                           step 8 of strategy 2 on hint data ("
                + Strategy2.HINT_RUN_NAME + ")");
        out.println("  strategy1-hint ROOT                               dictionary hints in the data of strategy1-v2");
        out.println("  strategy1-v4-train ROOT TRAIN_DIR                 train " + Strategy1Hint.RUN_NAME
                + " on that data with train.py");
        out.println("  strategy1-train ROOT                              step 8 of strategy 1 (" + Strategy1.RUN_NAME
                + ")");
        out.println("  strategy3-pairs ROOT URL=MODEL=WORKERS[,...]      steps 1 and 2 of strategy 3");
        out.println("  strategy3-dict ROOT                               step 3 of strategy 3");
        out.println("  strategy3-data ROOT TEST_A TEST_B                 steps 4 and 5 of strategy 3");
        out.println("  strategy3-train ROOT                              step 6 of strategy 3 (" + Strategy3.RUN_NAME
                + ")");
        out.println("  strategy3-train-h200 ROOT                         step 6 of strategy 3 on h200-01 (" + Strategy3.RUN_NAME
                + ")");
        out.println("  strategy3-hint ROOT                               dictionary hints in the context data of strategy 3");
        out.println("  strategy3-v4-train-h200 ROOT                      train " + Strategy3.HINT_RUN_NAME
                + " on that data on h200-01");
        out.println("  hint-strategy3-v4 ROOT CONVERSION_DUMP            measure strategy2-v4 and " + Strategy3.HINT_RUN_NAME
                + " with and without hints");
        out.println("  strategy3-eval ROOT                               steps 7 and 8 of strategy 3 (" + Strategy3.RUN_NAME
                + ")");
        out.println("  zenzai-local-build WORK                           build Zenzai in WORK on this machine");
        out.println("  zenzai-local-check WORK ITEMS PREVIOUS            first 100 items against the earlier output");
        out.println("  zenzai-inputs ROOT IN_DIR                         write the input files of both benchmarks");
        out.println("  zenzai-local-run WORK IN_DIR                      run Zenzai on the input files");
        out.println("  zenzai-local-collect WORK IN_DIR OUT_DIR          retry crashed files by row, write the outputs");
        out.println("  zenz-score ROOT                                   score zenz alone and write the table with it");
        out.println("  zenzai-score ROOT                                 score and write the table with Zenzai");
        out.println("  help                                              this list");
        return command.equals("help") ? 0 : 2;
    }
}
