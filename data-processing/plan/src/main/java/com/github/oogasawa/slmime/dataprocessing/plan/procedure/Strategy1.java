package com.github.oogasawa.slmime.dataprocessing.plan.procedure;

import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V2;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Count;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Destination;
import com.github.oogasawa.slmime.dataprocessing.plan.type.DictFixedBunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Llm;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Model;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.PairIntermediateData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Publication;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Split;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.List;
import java.util.Set;

/**
 * Strategy 1:
 * 1/5 of Wikipedia, Gemma-4, for engine versions 1 and 2.
 */
public final class Strategy1 {

    public record Result(PairIntermediateData wikipedia, Split split, PairIntermediateData fifth,
                         DictFixedBunsetsuData fixed, Model model, ContextData wikipediaEvalContext,
                         Table table, List<Publication> published) {
    }

    public static final List<String> BASELINES = List.of("Mozc", "Anthy");

    /**
     * The dump the 10,035 chunks were made from: 5.22's {@code jawiki-latest-pages-articles.xml.bz2}, which is the
     * 2026-07-01 dump. It is fixed so that a rerun reads the same bytes.
     */
    public static final String WIKIPEDIA_DUMP =
            "jawiki-20260701-pages-articles.xml.bz2, md5 47a1bdd67666e2554e9012919bc5ed4a";

    private Strategy1() {
    }

    public static Result run(Ops ops) {
        ops.step("S1.1", "make Wikipedia pair-intermediate data from the dump");
        PairIntermediateData wikipedia = ops.extract(ops.download(Origin.WIKIPEDIA, WIKIPEDIA_DUMP));

        ops.step("S1.2", "divide into eval and train/valid; select 1/5 of train/valid");
        Split split = ops.split(wikipedia);
        PairIntermediateData fifth = ops.fraction(split.trainValid(), Count.known(10_035));

        ops.step("S1.3", "remove rows with the same sentence as the eval set");
        PairIntermediateData noEval = ops.dropSameText(fifth, List.of(split.eval()));

        ops.step("S1.4", "Gemma-4 writes bunsetsu data; fix it with the dictionary");
        DictFixedBunsetsuData fixed = ops.dictfix(ops.bunsetsu(noEval, Llm.GEMMA4));
        // The comparison is with the 1/5 of S1.2, not with the output of S1.3.
        // A chunk whose rows were all removed is kept (as a file of its heading line only), so the count stays.
        ops.checkSameChunkCount(fixed, fifth);

        ops.step("S1.5", "make context data and train");
        ContextData context = ops.context(fixed);
        Model model = ops.train("strategy1 (no hints)", context, Set.of(V1, V2));

        ops.step("S1.6", "make eval context data; compare with Mozc and Anthy");
        ContextData evalContext = ops.context(ops.dictfix(ops.bunsetsu(split.eval(), Llm.GEMMA4)));
        Table table = ops.evaluate("strategy1 table", List.of(model), List.of(evalContext), BASELINES);

        ops.step("S1.7", "publish");
        Publication data = ops.publish(Destination.HF_DATASET_TRAINING_DATA, List.of(fixed));
        Publication pub = ops.publish(Destination.HF_MODEL, List.of(model, table));

        return new Result(wikipedia, split, fifth, fixed, model, evalContext, table, List.of(data, pub));
    }
}
