package com.github.oogasawa.slmime.dataprocessing.prod;

import java.util.List;

/**
 * Runs one operation: {@code java -jar prod-VERSION-shaded.jar OPERATION ARGUMENTS...}.
 * Run it without arguments to list the operations.
 */
public final class Main {

    /** The operations that can be run, in the order in which the usage text lists them. */
    private static final List<Operation> OPERATIONS = List.of(
            new SplitEvalOp(),
            new DropEvalSentencesOp(),
            new CleanReadingsOp(),
            new BuildContextDataOp(),
            new MakeCutTestsOp(),
            new CompareSystemsOp(),
            new AccuracyByLengthOp(),
            new SelectPagesOp(),
            new SampleByLengthOp(),
            new EngineRequestsOp(),
            new ScoreConversionsOp(),
            new EvaluateEngineOp(),
            new EffectTablesOp(),
            new EffectCountOp("effect-differs"),
            new EffectCountOp("effect-sample"),
            new EffectCountOp("effect-judge"),
            new EffectCountOp("effect-score"));

    /** Prevents instantiation; the class only has static members. */
    private Main() {
    }

    /**
     * Runs the operation named by the first argument with the remaining arguments and exits with its status.
     * Exits with 2 (usage on standard error) when no operation or an unknown one is given.
     *
     * @param args the operation name followed by its arguments
     * @throws Exception when the operation fails
     */
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.err.println("usage: java -jar prod-VERSION-shaded.jar OPERATION ARGUMENTS...");
            for (Operation op : OPERATIONS) {
                System.err.println("  " + op.name() + "  " + op.usage());
            }
            System.exit(2);
        }
        for (Operation op : OPERATIONS) {
            if (op.name().equals(args[0])) {
                System.exit(op.run(java.util.Arrays.copyOfRange(args, 1, args.length)));
            }
        }
        System.err.println("unknown operation: " + args[0]);
        System.exit(2);
    }
}
