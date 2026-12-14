package com.github.oogasawa.slmime.dataprocessing.plan;

import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V2;
import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V3;
import static com.github.oogasawa.slmime.dataprocessing.plan.EngineVersion.V4;

import java.util.List;
import java.util.Set;

/**
 * Strategy 2 of the workflow document (line 131):
 * Wikipedia and FineWeb-2 in 10 units, Qwen3.8, for engine versions 1,2 and 3,4.
 */
public final class Strategy2 {

    public record Result(Split finewebSplit, PairIntermediateData clean, List<PairIntermediateData> units,
                         DictFixedBunsetsuData fixed, Model contextModel, Model hintModel,
                         ContextData finewebEvalContext, Table table,
                         Publication published) {
    }

    private Strategy2() {
    }

    public static Result run(Ops ops, Strategy1.Result s1) {
        ops.step("S2.1", 135, "make FineWeb-2 pair-intermediate data from the parquet files");
        PairIntermediateData fineweb = ops.extract(ops.download(Origin.FINEWEB2));

        ops.step("S2.2", 148, "divide FineWeb-2 into eval and train/valid; remove rows with the same"
                + " sentence as the two eval sets from Wikipedia and FineWeb-2 train/valid");
        Split fwSplit = ops.split(fineweb);
        PairIntermediateData both = ops.union(List.of(s1.split().trainValid(), fwSplit.trainValid()), Selection.ALL);
        PairIntermediateData clean = ops.dropSameText(both, List.of(s1.split().eval(), fwSplit.eval()));

        ops.step("S2.3", 161, "cut into 10 units");
        ops.undetermined("units are cut from \"the chunk order file\" (line 163), which no earlier step makes");
        List<PairIntermediateData> units = ops.units(clean, 10);

        ops.step("S2.4", 164, "Qwen3.8 writes bunsetsu data; fix it with the dictionary");
        List<DictFixedBunsetsuData> fixedUnits = units.stream().map(u -> ops.dictfix(ops.bunsetsu(u, Llm.QWEN38))).toList();
        DictFixedBunsetsuData fixed = ops.union(fixedUnits, Selection.ALL);

        ops.step("S2.5", 169, "train the model for versions 1,2 and the model for versions 3,4");
        ContextData context = ops.context(fixed);
        HintData hints = ops.hint(context, null);
        Model contextModel = ops.train("strategy2 (no hints)", context, Set.of(V1, V2));
        Model hintModel = ops.train("strategy2 (hints)", hints, Set.of(V3, V4));

        ops.step("S2.6", 182, "make FineWeb-2 eval context data; compare with Mozc and Anthy");
        ContextData fwEvalContext = ops.context(ops.dictfix(ops.bunsetsu(fwSplit.eval(), Llm.QWEN38)));
        Table table = ops.evaluate("strategy2 table", List.of(contextModel, hintModel),
                List.of(s1.wikipediaEvalContext(), fwEvalContext), Strategy1.BASELINES);
        ops.undetermined("two eval sets (Wikipedia and FineWeb-2) are measured, but line 183 describes"
                + " one table with two model columns; whether there is one table per eval set is not stated");

        ops.step("S2.7", 194, "publish");
        ops.undetermined("line 195 says the FineWeb-2 part of the bunsetsu data is not published;"
                + " whether the Wikipedia part (written by Qwen3.8) is published is not stated");
        Publication pub = ops.publish(Destination.HF_MODEL_WIKIPEDIA_FINEWEB2,
                List.of(contextModel, hintModel, table, fwSplit.trainValid()));

        return new Result(fwSplit, clean, units, fixed, contextModel, hintModel, fwEvalContext, table, pub);
    }
}
