package com.github.oogasawa.slmime.dataprocessing.plan.procedure;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

/** Runs the whole plan: strategies 1 to 3 and the comparison table. */
public final class Plan {

    public record Result(Strategy1.Result s1, Strategy2.Result s2, Strategy3.Result s3, Table comparison) {
    }

    private Plan() {
    }

    public static Result run(Ops ops) {
        Strategy1.Result s1 = Strategy1.run(ops);
        Strategy2.Result s2 = Strategy2.run(ops, s1);
        Strategy3.Result s3 = Strategy3.run(ops, s1);
        Table comparison = Comparison.run(ops, s1, s2, s3);
        return new Result(s1, s2, s3, comparison);
    }
}
