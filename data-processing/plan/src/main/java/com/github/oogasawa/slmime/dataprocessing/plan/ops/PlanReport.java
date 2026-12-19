package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.github.oogasawa.slmime.dataprocessing.plan.procedure.Plan;

/** Prints the run of the plan on synthetic chunk ids. */
public final class PlanReport {

    private PlanReport() {
    }

    public static void main(String[] args) {
        SetOps ops = new SetOps(1000, 400);
        Plan.run(ops);
        System.out.print(ops.report());
    }
}
