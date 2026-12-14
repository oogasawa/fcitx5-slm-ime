package com.github.oogasawa.slmime.dataprocessing.plan;

import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V2;

import java.util.List;
import java.util.Set;

/**
 * Strategy 1 of the workflow document (SlmImeModelWorkflow_261212_oo01, line 57):
 * 1/5 of Wikipedia, Gemma-4, for engine versions 1 and 2.
 */
public final class Strategy1 {

    public record Result(PairIntermediateData wikipedia, Split split, PairIntermediateData fifth,
                         DictFixedBunsetsuData fixed, Model model, ContextData wikipediaEvalContext,
                         Table table, List<Publication> published) {
    }

    public static final List<String> BASELINES = List.of("Mozc", "Anthy");

    private Strategy1() {
    }

    public static Result run(Ops ops) {
        ops.step("S1.1", 61, "make Wikipedia pair-intermediate data from the dump");
        PairIntermediateData wikipedia = ops.extract(ops.download(Origin.WIKIPEDIA));

        ops.step("S1.2", 78, "divide into eval and train/valid; select 1/5 of train/valid");
        Split split = ops.split(wikipedia);
        PairIntermediateData fifth = ops.fraction(split.trainValid(), Count.known(10_035));
        ops.undetermined("step 1 reads \"the latest dump\" (line 63), but the 10,035 chunks"
                + " that line 81 expects are for the 2026-07-01 dump");

        ops.step("S1.3", 82, "remove rows with the same sentence as the eval set");
        PairIntermediateData noEval = ops.dropSameText(fifth, List.of(split.eval()));

        ops.step("S1.4", 87, "Gemma-4 writes bunsetsu data; fix it with the dictionary");
        DictFixedBunsetsuData fixed = ops.dictfix(ops.bunsetsu(noEval, Llm.GEMMA4));
        // Line 99 compares with "the 1/5 of step 2", not with the output of step 3.
        ops.checkSameChunkCount(fixed, fifth);

        ops.step("S1.5", 100, "make context data and train");
        ContextData context = ops.context(fixed);
        Model model = ops.train("strategy1 (no hints)", context, Set.of(V1, V2));

        ops.step("S1.6", 113, "make eval context data; compare with Mozc and Anthy");
        ContextData evalContext = ops.context(ops.dictfix(ops.bunsetsu(split.eval(), Llm.GEMMA4)));
        Table table = ops.evaluate("strategy1 table", List.of(model), List.of(evalContext), BASELINES);

        ops.step("S1.7", 126, "publish");
        Publication data = ops.publish(Destination.HF_DATASET_TRAINING_DATA, List.of(fixed));
        Publication pub = ops.publish(Destination.HF_MODEL, List.of(model, table));

        return new Result(wikipedia, split, fifth, fixed, model, evalContext, table, List.of(data, pub));
    }
}
