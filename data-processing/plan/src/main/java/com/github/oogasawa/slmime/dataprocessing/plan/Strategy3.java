package com.github.oogasawa.slmime.dataprocessing.plan;

import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V2;

import java.util.List;
import java.util.Set;

/**
 * Strategy 3 of the workflow document (line 199):
 * the whole of Wikipedia, Gemma-4, for engine versions 1 and 2.
 */
public final class Strategy3 {

    public record Result(PairIntermediateData rest, DictFixedBunsetsuData fixed, DictFixedBunsetsuData whole,
                         Model model, Table table,
                         List<Publication> published) {
    }

    private Strategy3() {
    }

    public static Result run(Ops ops, Strategy1.Result s1) {
        ops.step("S3.1", 203, "remove rows with the same sentence as the eval set from the remaining 4/5");
        PairIntermediateData rest = ops.rest(s1.split().trainValid(), s1.fifth());
        PairIntermediateData noEval = ops.dropSameText(rest, List.of(s1.split().eval()));

        ops.step("S3.2", 208, "Gemma-4 writes bunsetsu data; fix it with the dictionary");
        DictFixedBunsetsuData fixed = ops.dictfix(ops.bunsetsu(noEval, Llm.GEMMA4));
        ops.checkSameChunkCount(fixed, noEval);

        ops.step("S3.3", 221, "train on the 1/5 of strategy 1 and the remaining 4/5 together");
        DictFixedBunsetsuData whole = ops.union(List.of(s1.fixed(), fixed), new Selection("1/5 + remaining 4/5"));
        Model model = ops.train("strategy3 (no hints)", ops.context(whole), Set.of(V1, V2));

        ops.step("S3.4", 224, "compare with Mozc and Anthy");
        Table table = ops.evaluate("strategy3 table", List.of(model), List.of(s1.wikipediaEvalContext()),
                Strategy1.BASELINES);

        ops.step("S3.5", 227, "publish as the next version");
        Publication data = ops.publish(Destination.HF_DATASET_TRAINING_DATA, List.of(whole));
        Publication pub = ops.publish(Destination.HF_MODEL, List.of(model, table));
        ops.undetermined("this step publishes \"the next version\" to the repositories of S1.7 (line 229),"
                + " but line 262 says publishing waits for no other strategy; the order of S1.7 and S3.5"
                + " is not fixed");

        return new Result(rest, fixed, whole, model, table, List.of(data, pub));
    }
}
