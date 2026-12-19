package com.github.oogasawa.slmime.dataprocessing.plan.procedure;

import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V1;
import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V2;
import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V3;
import static com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion.V4;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkOrder;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Destination;
import com.github.oogasawa.slmime.dataprocessing.plan.type.DictFixedBunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.HintData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Llm;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Model;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.PairIntermediateData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Publication;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Selection;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Split;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.List;
import java.util.Set;

/**
 * Strategy 2:
 * Wikipedia and FineWeb-2 in 10 units, Qwen3.8, for engine versions 1,2 and 3,4.
 */
public final class Strategy2 {

    public record Result(Split finewebSplit, PairIntermediateData clean, ChunkOrder order,
                         List<PairIntermediateData> units, DictFixedBunsetsuData fixed,
                         Model contextModel, Model hintModel, ContextData finewebEvalContext,
                         HintData wikipediaEvalHint, HintData finewebEvalHint,
                         Table wikipediaTable, Table finewebTable, Publication published) {
    }

    /** The dictionary whose words become hints; the default of {@code HINTS_TABLE} in {@code train_units.sbatch}. */
    public static final String HINT_DICTIONARY = "dict/hard_words2b.tsv";

    private Strategy2() {
    }

    public static Result run(Ops ops, Strategy1.Result s1) {
        ops.step("S2.1", "make FineWeb-2 pair-intermediate data from the parquet files");
        PairIntermediateData fineweb = ops.extract(ops.download(Origin.FINEWEB2, null));

        ops.step("S2.2", "divide FineWeb-2 into eval and train/valid; remove rows with the same"
                + " sentence as the two eval sets from Wikipedia and FineWeb-2 train/valid");
        Split fwSplit = ops.split(fineweb);
        PairIntermediateData both = ops.union(List.of(s1.split().trainValid(), fwSplit.trainValid()), Selection.ALL);
        PairIntermediateData clean = ops.dropSameText(both, List.of(s1.split().eval(), fwSplit.eval()));

        ops.step("S2.3", "write the chunk order file, then cut into 10 units");
        ChunkOrder order = ops.order(clean);
        List<PairIntermediateData> units = ops.units(clean, order, 10);

        ops.step("S2.4", "Qwen3.8 writes bunsetsu data; fix it with the dictionary");
        List<DictFixedBunsetsuData> fixedUnits = units.stream().map(u -> ops.dictfix(ops.bunsetsu(u, Llm.QWEN38))).toList();
        DictFixedBunsetsuData fixed = ops.union(fixedUnits, Selection.ALL);

        ops.step("S2.5", "train the model for versions 1,2 and the model for versions 3,4");
        ContextData context = ops.context(fixed);
        HintData hints = ops.hint(context, HINT_DICTIONARY);
        Model contextModel = ops.train("strategy2 (no hints)", context, Set.of(V1, V2));
        Model hintModel = ops.train("strategy2 (hints)", hints, Set.of(V3, V4));

        ops.step("S2.6", "make eval context data and eval hint data; compare with Mozc and Anthy, one table per eval set");
        ContextData fwEvalContext = ops.context(ops.dictfix(ops.bunsetsu(fwSplit.eval(), Llm.QWEN38)));
        // The model that learned from hint data is measured on eval data with hints from the same dictionary.
        HintData wikipediaEvalHint = ops.hint(s1.wikipediaEvalContext(), HINT_DICTIONARY);
        HintData fwEvalHint = ops.hint(fwEvalContext, HINT_DICTIONARY);
        List<Model> models = List.of(contextModel, hintModel);
        Table wikipediaTable = ops.evaluate("strategy2 table (Wikipedia eval)", models,
                List.of(s1.wikipediaEvalContext(), wikipediaEvalHint), Strategy1.BASELINES);
        Table fwTable = ops.evaluate("strategy2 table (FineWeb-2 eval)", models,
                List.of(fwEvalContext, fwEvalHint), Strategy1.BASELINES);

        ops.step("S2.7", "publish");
        // Data written by Qwen3.8 is not published, from Wikipedia or from FineWeb-2: only the models, the tables and
        // the FineWeb-2 pair-intermediate data go out.
        Publication pub = ops.publish(Destination.HF_MODEL_WIKIPEDIA_FINEWEB2,
                List.of(contextModel, hintModel, wikipediaTable, fwTable, fwSplit.trainValid()));

        return new Result(fwSplit, clean, order, units, fixed, contextModel, hintModel, fwEvalContext,
                wikipediaEvalHint, fwEvalHint, wikipediaTable, fwTable, pub);
    }
}
