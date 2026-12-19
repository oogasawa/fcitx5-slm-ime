package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.procedure.Plan;
import com.github.oogasawa.slmime.dataprocessing.plan.procedure.Strategy1;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Chunk;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkedData;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Runs the plan as a program on synthetic chunk ids and checks it. */
@Tag("SlmImePlanPoC_261213_oo01")
class WorkflowPlanTest {

    private SetOps ops;
    private Plan.Result plan;

    @BeforeEach
    void runPlan() {
        ops = new SetOps(1000, 400);
        plan = Plan.run(ops);
    }

    private static void assertPartition(ChunkedData whole, List<? extends ChunkedData> parts) {
        SortedSet<Chunk> union = new TreeSet<>();
        for (int i = 0; i < parts.size(); i++) {
            for (int j = i + 1; j < parts.size(); j++) {
                Set<Chunk> overlap = new TreeSet<>(parts.get(i).chunks());
                overlap.retainAll(parts.get(j).chunks());
                assertTrue(overlap.isEmpty(), "[" + parts.get(i).name() + "] and [" + parts.get(j).name()
                        + "] share chunks " + overlap);
            }
            union.addAll(parts.get(i).chunks());
        }
        assertEquals(whole.chunks(), union, "the parts do not cover [" + whole.name() + "]");
    }

    @Test
    void splitsHaveNoGapsOrOverlaps() {
        Strategy1.Result s1 = plan.s1();
        assertPartition(s1.wikipedia(), List.of(s1.split().eval(), s1.split().trainValid()));
        assertPartition(s1.split().trainValid(), List.of(s1.fifth(), plan.s3().rest()));
        assertPartition(plan.s2().clean(), plan.s2().units());
    }

    @Test
    void crossStrategyDependenciesMatchTheParallelSection() {
        // The steps of one strategy that use the result of a step of another strategy. S3.5 waits for S1.7,
        // because it publishes the next version into the repositories S1.7 made.
        Map<String, Set<String>> expected = new TreeMap<>(Map.of(
                "S2.2", Set.of("S1.2"),
                "S3.1", Set.of("S1.2"),
                "S3.3", Set.of("S1.4"),
                "S2.6", Set.of("S1.6"),
                "S3.4", Set.of("S1.6"),
                "S3.5", Set.of("S1.7")));
        Map<String, Set<String>> actual = new TreeMap<>();
        ops.dependencies().forEach((step, producers) -> {
            if (step.startsWith("C.")) {
                return;
            }
            String strategy = step.substring(0, 2);
            Set<String> other = new TreeSet<>();
            producers.stream().filter(p -> !p.startsWith(strategy)).forEach(other::add);
            if (!other.isEmpty()) {
                actual.put(step, other);
            }
        });
        assertEquals(expected, actual);
    }

    @Test
    void comparisonTableHasSixColumns() {
        // Strategy 1, strategy 2 (two models), strategy 3, Mozc, Anthy.
        assertEquals(List.of("strategy1 (no hints)", "strategy2 (no hints)", "strategy2 (hints)",
                "strategy3 (no hints)", "Mozc", "Anthy"), plan.comparison().columns());
    }

    @Test
    void noRequirementViolations() {
        assertTrue(ops.violations().isEmpty(), "requirement violations:\n- "
                + String.join("\n- ", ops.violations()));
    }

    @Test
    void noUndeterminedDecisions() {
        assertTrue(ops.undeterminedDecisions().isEmpty(), "decisions the plan does not make:\n- "
                + String.join("\n- ", ops.undeterminedDecisions()));
    }

    @Test
    void writesReport() throws IOException {
        String report = ops.report();
        Files.writeString(Path.of("target", "plan-report.txt"), report);
        System.out.print(report);
        assertTrue(report.contains("S1.1"));
    }
}
