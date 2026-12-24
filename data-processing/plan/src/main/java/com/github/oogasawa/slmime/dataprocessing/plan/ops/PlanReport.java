package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy1;
import com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy2;
import com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy3;
import java.io.IOException;

/** Entry point that gives the whole picture: runs strategies 1, 2 and 3 in order. */
public final class PlanReport {

    /** Not instantiable: it is run by its {@code main}. */
    private PlanReport() {
    }

    /**
     * Runs strategies 1, 2 and 3 in order.
     *
     * @param args not used
     * @throws IOException          if a step of a strategy fails to read or write its data
     * @throws InterruptedException if a step of a strategy is interrupted
     */
    public static void main(String[] args) throws IOException, InterruptedException {
        Strategy1.run();
        Strategy2.run();
        Strategy3.run();
    }
}
