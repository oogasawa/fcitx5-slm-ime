package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Artifact;
import com.github.oogasawa.slmime.dataprocessing.plan.type.BunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkOrder;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkedData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Count;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Destination;
import com.github.oogasawa.slmime.dataprocessing.plan.type.DictFixedBunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion;
import com.github.oogasawa.slmime.dataprocessing.plan.type.HintData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Llm;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Model;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.PairIntermediateData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Publication;
import com.github.oogasawa.slmime.dataprocessing.plan.type.RawData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Selection;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Split;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The production {@link Ops}: it runs the plan through another {@code Ops} (which checks what each operation
 * requires of its inputs and adds the properties to its output) and, for every call that is one of the table
 * operations, writes down which {@link com.github.oogasawa.slmime.dataprocessing.prod.Operation} of the module
 * {@code prod} does that work. A run of the plan with this class therefore yields the list of operation calls, in
 * order, with the step each belongs to; each is then executed with
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.Main} and its arguments.
 */
public final class ProdOps implements Ops {

    /** One call of the plan that is done by an operation of this module. */
    public record Call(String step, String operation) {
    }

    private final Ops plan;
    private final List<Call> calls = new ArrayList<>();
    private String currentStep = "";

    public ProdOps(Ops plan) {
        this.plan = plan;
    }

    /** The table operations the plan called, in order. */
    public List<Call> calls() {
        return calls;
    }

    private void call(String operation) {
        calls.add(new Call(currentStep, operation));
    }

    @Override
    public void step(String id, String what) {
        currentStep = id;
        plan.step(id, what);
    }

    @Override
    public void undetermined(String what) {
        plan.undetermined(what);
    }

    @Override
    public RawData download(Origin origin, String edition) {
        return plan.download(origin, edition);
    }

    @Override
    public PairIntermediateData extract(RawData raw) {
        return plan.extract(raw);
    }

    @Override
    public Split split(PairIntermediateData all) {
        call("split-eval");
        return plan.split(all);
    }

    @Override
    public PairIntermediateData fraction(PairIntermediateData trainValid, Count recordedChunks) {
        return plan.fraction(trainValid, recordedChunks);
    }

    @Override
    public PairIntermediateData rest(PairIntermediateData trainValid, PairIntermediateData fifth) {
        return plan.rest(trainValid, fifth);
    }

    @Override
    public PairIntermediateData dropSameText(PairIntermediateData train, List<PairIntermediateData> evals) {
        call("drop-eval-sentences");
        return plan.dropSameText(train, evals);
    }

    @Override
    public ChunkOrder order(PairIntermediateData set) {
        return plan.order(set);
    }

    @Override
    public List<PairIntermediateData> units(PairIntermediateData set, ChunkOrder order, int n) {
        return plan.units(set, order, n);
    }

    @Override
    public BunsetsuData bunsetsu(PairIntermediateData pairs, Llm llm) {
        return plan.bunsetsu(pairs, llm);
    }

    @Override
    public DictFixedBunsetsuData dictfix(BunsetsuData bunsetsu) {
        call("clean-readings");
        return plan.dictfix(bunsetsu);
    }

    @Override
    public <T extends ChunkedData> T union(List<T> parts, Selection selection) {
        return plan.union(parts, selection);
    }

    @Override
    public ContextData context(DictFixedBunsetsuData fixed) {
        call("build-context-data");
        return plan.context(fixed);
    }

    @Override
    public HintData hint(ContextData context, String dictionary) {
        return plan.hint(context, dictionary);
    }

    @Override
    public Model train(String name, ContextData data, Set<EngineVersion> versions) {
        return plan.train(name, data, versions);
    }

    @Override
    public Model train(String name, HintData data, Set<EngineVersion> versions) {
        return plan.train(name, data, versions);
    }

    @Override
    public Table evaluate(String name, List<Model> models, List<? extends ChunkedData> evals,
                          List<String> baselines) {
        call("compare-systems");
        call("accuracy-by-length");
        return plan.evaluate(name, models, evals, baselines);
    }

    @Override
    public Publication publish(Destination destination, List<Artifact> items) {
        return plan.publish(destination, items);
    }

    @Override
    public Publication publishNextVersion(Publication previous, List<Artifact> items) {
        return plan.publishNextVersion(previous, items);
    }

    @Override
    public void checkSameChunkCount(ChunkedData made, ChunkedData reference) {
        plan.checkSameChunkCount(made, reference);
    }
}
