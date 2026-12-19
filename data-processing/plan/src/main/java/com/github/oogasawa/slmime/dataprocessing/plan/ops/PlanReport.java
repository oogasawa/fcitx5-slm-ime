package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy1;
import com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy2;
import com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy3;

/** Entry point that gives the whole picture: runs strategies 1, 2 and 3 in order. */
public final class PlanReport {

    private PlanReport() {
    }

    public static void main(String[] args) {
        Strategy1.run();
        Strategy2.run();
        Strategy3.run();
    }
}
