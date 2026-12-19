package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import java.util.Arrays;

import com.github.oogasawa.slmime.dataprocessing.testa.TestA;
import com.github.oogasawa.slmime.dataprocessing.testb.TestB;

/** Entry point: calls test-A or test-B by the first argument and passes the rest to it. */
public final class PlanReport {

    static final String USAGE = "usage: PlanReport testA|testB [ARGS...]";

    private PlanReport() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            throw new IllegalArgumentException(USAGE);
        }
        String[] rest = Arrays.copyOfRange(args, 1, args.length);
        switch (args[0]) {
            case "testA" -> TestA.main(rest);
            case "testB" -> TestB.main(rest);
            default -> throw new IllegalArgumentException("unknown command: " + args[0] + "\n" + USAGE);
        }
    }
}
