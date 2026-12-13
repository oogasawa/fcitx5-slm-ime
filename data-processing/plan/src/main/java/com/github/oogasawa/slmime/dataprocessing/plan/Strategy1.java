package com.github.oogasawa.slmime.dataprocessing.plan;

import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V2;

import java.util.List;
import java.util.Set;

/**
 * Strategy 1 of the workflow document (SlmImeModelWorkflow_261212_oo01, line 60):
 * 1/5 of Wikipedia, Gemma-4, for engine versions 1 and 2.
 */
public final class Strategy1 {

    public record Result(ChunkSet wikipedia, Split split, ChunkSet fifth, ChunkSet fixed, Model model,
                         ChunkSet wikipediaEvalContext, Table table, List<Publication> published) {
    }

    public static final List<String> BASELINES = List.of("Mozc", "Anthy");

    private Strategy1() {
    }

    public static Result run(Ops ops) {
        ops.step("S1.1", 64, "make Wikipedia pair-intermediate data from the dump");
        ChunkSet wikipedia = ops.extract(Origin.WIKIPEDIA);

        ops.step("S1.2", 81, "divide into eval and train/valid; select 1/5 of train/valid");
        Split split = ops.split(wikipedia);
        ChunkSet fifth = ops.fraction(split.trainValid(), Count.known(10_035));
        ops.undetermined("step 1 reads \"the latest dump\" (line 66), but the 10,035 chunks"
                + " that line 84 expects are for the 2026-07-01 dump");

        ops.step("S1.3", 85, "remove rows with the same sentence as the eval set");
        ChunkSet noEval = ops.dropSameText(fifth, List.of(split.eval()));

        ops.step("S1.4", 90, "Gemma-4 writes bunsetsu data; fix it with the dictionary");
        ChunkSet fixed = ops.dictfix(ops.bunsetsu(noEval, Llm.GEMMA4));
        // Line 102 compares with "the 1/5 of step 2", not with the output of step 3.
        ops.checkSameChunkCount(fixed, fifth);

        ops.step("S1.5", 103, "make context data and train");
        ChunkSet context = ops.context(fixed);
        Model model = ops.train("strategy1 (no hints)", context, Set.of(V1, V2));

        ops.step("S1.6", 116, "make eval context data; compare with Mozc and Anthy");
        ChunkSet evalContext = ops.context(ops.dictfix(ops.bunsetsu(split.eval(), Llm.GEMMA4)));
        Table table = ops.evaluate("strategy1 table", List.of(model), List.of(evalContext), BASELINES);

        ops.step("S1.7", 129, "publish");
        Publication data = ops.publish(Destination.HF_DATASET_TRAINING_DATA, List.of(fixed));
        Publication pub = ops.publish(Destination.HF_MODEL, List.of(model, table));

        return new Result(wikipedia, split, fifth, fixed, model, evalContext, table, List.of(data, pub));
    }
}
