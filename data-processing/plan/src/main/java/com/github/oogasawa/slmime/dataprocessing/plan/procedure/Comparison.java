package com.github.oogasawa.slmime.dataprocessing.plan.procedure;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.List;

/** The comparison table of the three strategies. */
public final class Comparison {

    private Comparison() {
    }

    public static Table run(Ops ops, Strategy1.Result s1, Strategy2.Result s2, Strategy3.Result s3) {
        ops.step("C.1", "put the accuracy of the three strategies in one table");
        return ops.evaluate("comparison table",
                List.of(s1.model(), s2.contextModel(), s2.hintModel(), s3.model()),
                List.of(s1.wikipediaEvalContext(), s2.wikipediaEvalHint()), Strategy1.BASELINES);
    }
}
