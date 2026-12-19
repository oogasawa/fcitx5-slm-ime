package com.github.oogasawa.slmime.dataprocessing.plan.procedure;

import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V2;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.DictFixedBunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Llm;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Model;
import com.github.oogasawa.slmime.dataprocessing.plan.type.PairIntermediateData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Publication;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Selection;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.List;
import java.util.Set;

/**
 * Strategy 3:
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
        ops.step("S3.1", "remove rows with the same sentence as the eval set from the remaining 4/5");
        PairIntermediateData rest = ops.rest(s1.split().trainValid(), s1.fifth());
        PairIntermediateData noEval = ops.dropSameText(rest, List.of(s1.split().eval()));

        ops.step("S3.2", "Gemma-4 writes bunsetsu data; fix it with the dictionary");
        DictFixedBunsetsuData fixed = ops.dictfix(ops.bunsetsu(noEval, Llm.GEMMA4));
        ops.checkSameChunkCount(fixed, noEval);

        ops.step("S3.3", "train on the 1/5 of strategy 1 and the remaining 4/5 together");
        DictFixedBunsetsuData whole = ops.union(List.of(s1.fixed(), fixed), new Selection("1/5 + remaining 4/5"));
        Model model = ops.train("strategy3 (no hints)", ops.context(whole), Set.of(V1, V2));

        ops.step("S3.4", "compare with Mozc and Anthy");
        Table table = ops.evaluate("strategy3 table", List.of(model), List.of(s1.wikipediaEvalContext()),
                Strategy1.BASELINES);

        ops.step("S3.5", "publish as the next version");
        // The next version goes into the repositories of S1.7, so S3.5 comes after S1.7.
        Publication data = ops.publishNextVersion(s1.published().get(0), List.of(whole));
        Publication pub = ops.publishNextVersion(s1.published().get(1), List.of(model, table));

        return new Result(rest, fixed, whole, model, table, List.of(data, pub));
    }
}
