package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.Plan;
import com.github.oogasawa.slmime.dataprocessing.plan.SetOps;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ProdOpsTest {

    @Test
    void theWholePlanRunsThroughProdOpsLikeThroughSetOps() {
        SetOps direct = new SetOps(1000, 400);
        Plan.run(direct);
        SetOps inner = new SetOps(1000, 400);
        ProdOps prod = new ProdOps(inner);
        Plan.run(prod);
        assertEquals(direct.steps(), inner.steps());
        assertEquals(direct.violations(), inner.violations());
        assertEquals(direct.undeterminedDecisions(), inner.undeterminedDecisions());
    }

    @Test
    void everyTableOperationIsCalledByTheCallsOfThePlan() {
        ProdOps prod = new ProdOps(new SetOps(1000, 400));
        Plan.run(prod);
        Set<String> called = prod.calls().stream().map(ProdOps.Call::operation).collect(Collectors.toSet());
        assertTrue(called.containsAll(Set.of("split-eval", "drop-eval-sentences", "clean-readings",
                "build-context-data", "compare-systems", "accuracy-by-length")), called.toString());
    }
}
