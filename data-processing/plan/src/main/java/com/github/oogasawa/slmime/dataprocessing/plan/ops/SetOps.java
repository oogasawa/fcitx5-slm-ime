package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.github.oogasawa.slmime.dataprocessing.plan.Ops;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Artifact;
import com.github.oogasawa.slmime.dataprocessing.plan.type.BunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Chunk;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkOrder;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ChunkedData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.ContextData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Correspondence;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Count;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Dataset;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Derivation;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Destination;
import com.github.oogasawa.slmime.dataprocessing.plan.type.DictFixedBunsetsuData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.EngineVersion;
import com.github.oogasawa.slmime.dataprocessing.plan.type.HintData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Llm;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Model;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.PairIntermediateData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Property;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Publication;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.RawData;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Selection;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Split;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Table;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Runs the plan on synthetic chunk ids. It computes only sets, counts and properties,
 * so the whole plan runs in well under a second. Requirement failures and undetermined
 * decisions are collected, not thrown, so that one run shows all of them.
 */
public final class SetOps implements Ops {

    /** One step of the plan as it was run. */
    public record StepRecord(String id, String what, List<String> inputs, List<String> outputs) {
    }

    private final int wikipediaChunks;
    private final int finewebChunks;

    private final List<StepRecord> steps = new ArrayList<>();
    private final Map<String, SortedSet<String>> dependencies = new TreeMap<>();
    private final List<String> violations = new ArrayList<>();
    private final List<String> undetermined = new ArrayList<>();
    private StepRecord current;

    public SetOps(int wikipediaChunks, int finewebChunks) {
        this.wikipediaChunks = wikipediaChunks;
        this.finewebChunks = finewebChunks;
    }

    public List<StepRecord> steps() {
        return steps;
    }

    /** For each step, the steps whose results it uses. */
    public Map<String, SortedSet<String>> dependencies() {
        return dependencies;
    }

    public List<String> violations() {
        return violations;
    }

    public List<String> undeterminedDecisions() {
        return undetermined;
    }

    @Override
    public void step(String id, String what) {
        current = new StepRecord(id, what, new ArrayList<>(), new ArrayList<>());
        steps.add(current);
    }

    @Override
    public void undetermined(String what) {
        undetermined.add(where() + what);
    }

    private String where() {
        return current.id() + ": ";
    }

    private void require(boolean ok, String message) {
        if (!ok) {
            violations.add(where() + message);
        }
    }

    private void use(Artifact... inputs) {
        for (Artifact a : inputs) {
            String entry = "[" + a.name() + "] from " + a.producedBy();
            if (!current.inputs().contains(entry)) {
                current.inputs().add(entry);
            }
            if (!a.producedBy().equals(current.id())) {
                dependencies.computeIfAbsent(current.id(), k -> new TreeSet<>()).add(a.producedBy());
            }
        }
    }

    private <T extends Artifact> T out(T a) {
        current.outputs().add(a.describe());
        return a;
    }

    private Derivation madeFrom(List<? extends Dataset> from, Correspondence files, Correspondence rows) {
        return new Derivation(current.id(), new ArrayList<>(from), files, rows);
    }

    @Override
    public RawData download(Origin origin, String edition) {
        return out(new RawData(origin, edition, madeFrom(List.of(), Correspondence.ONE_TO_ONE, Correspondence.ONE_TO_ONE)));
    }

    @Override
    public PairIntermediateData extract(RawData raw) {
        use(raw);
        Origin origin = raw.origin();
        int n = origin == Origin.WIKIPEDIA ? wikipediaChunks : finewebChunks;
        String prefix = origin == Origin.WIKIPEDIA ? "wiki_" : "fw_";
        SortedSet<Chunk> chunks = new TreeSet<>();
        for (int i = 0; i < n; i++) {
            chunks.add(new Chunk(origin, String.format("%s%07d", prefix, i)));
        }
        // Wikipedia: one dump becomes many chunks of 200 paragraphs, and a paragraph becomes sentences.
        // FineWeb-2: a chunk is built from runs of good sentences of several documents; other sentences drop.
        Derivation d = origin == Origin.WIKIPEDIA
                ? madeFrom(List.of(raw), Correspondence.ONE_TO_MANY, Correspondence.ONE_TO_MANY)
                : madeFrom(List.of(raw), Correspondence.NOT_ONE_TO_ONE, Correspondence.SOME_DROPPED);
        Set<Property> props = origin == Origin.FINEWEB2 ? Set.of(Property.PAGE_IDS_KEPT) : Set.of();
        return out(new PairIntermediateData(EnumSet.of(origin), EnumSet.allOf(Purpose.class), Selection.ALL,
                chunks, Count.unknown("not recorded in the plan"), props, d));
    }

    @Override
    public Split split(PairIntermediateData all) {
        use(all);
        SortedSet<Chunk> eval = new TreeSet<>();
        SortedSet<Chunk> rest = new TreeSet<>();
        int i = 0;
        for (Chunk c : all.chunks()) {
            (i++ % 20 == 0 ? eval : rest).add(c);
        }
        Count unknown = Count.unknown("not recorded in the plan");
        Derivation d = madeFrom(List.of(all), Correspondence.SOME_DROPPED, Correspondence.ONE_TO_ONE);
        PairIntermediateData e = new PairIntermediateData(all.origins(), EnumSet.of(Purpose.EVAL),
                all.selection(), eval, unknown, all.properties(), d);
        PairIntermediateData t = new PairIntermediateData(all.origins(), EnumSet.of(Purpose.TRAIN, Purpose.VALID),
                all.selection(), rest, unknown, all.properties(), d);
        out(e);
        out(t);
        return new Split(e, t);
    }

    @Override
    public PairIntermediateData fraction(PairIntermediateData trainValid, Count recordedChunks) {
        use(trainValid);
        SortedSet<Chunk> picked = new TreeSet<>();
        int i = 0;
        for (Chunk c : trainValid.chunks()) {
            if (i++ % 5 == 0) {
                picked.add(c);
            }
        }
        return out(trainValid.with(trainValid.origins(), Selection.FIFTH, picked, recordedChunks,
                trainValid.properties(),
                madeFrom(List.of(trainValid), Correspondence.SOME_DROPPED, Correspondence.ONE_TO_ONE)));
    }

    @Override
    public PairIntermediateData rest(PairIntermediateData trainValid, PairIntermediateData fifth) {
        use(trainValid, fifth);
        require(trainValid.chunks().containsAll(fifth.chunks()),
                "[" + fifth.name() + "] is not a part of [" + trainValid.name() + "]");
        SortedSet<Chunk> r = new TreeSet<>(trainValid.chunks());
        r.removeAll(fifth.chunks());
        return out(trainValid.with(trainValid.origins(), Selection.REST_FOUR_FIFTHS, r,
                Count.unknown("not recorded in the plan"), trainValid.properties(),
                madeFrom(List.of(trainValid, fifth), Correspondence.SOME_DROPPED, Correspondence.ONE_TO_ONE)));
    }

    @Override
    public PairIntermediateData dropSameText(PairIntermediateData train, List<PairIntermediateData> evals) {
        use(train);
        evals.forEach(this::use);
        Set<Property> props = new HashSet<>(train.properties());
        for (PairIntermediateData e : evals) {
            require(e.purposes().equals(Set.of(Purpose.EVAL)), "[" + e.name() + "] is not an eval set");
            props.add(Property.noSameTextAs(e));
        }
        List<Dataset> from = new ArrayList<>(List.of(train));
        from.addAll(evals);
        return out(train.with(train.origins(), train.selection(), train.chunks(),
                // A chunk whose rows are all removed is kept (as a file of its heading line only), so the count stays.
                train.chunkCount(),
                props, madeFrom(from, Correspondence.ONE_TO_ONE, Correspondence.SOME_DROPPED)));
    }

    @Override
    public ChunkOrder order(PairIntermediateData set) {
        use(set);
        return out(new ChunkOrder(set, set.chunks(), current.id()));
    }

    @Override
    public List<PairIntermediateData> units(PairIntermediateData set, ChunkOrder order, int n) {
        use(set, order);
        require(order.chunks().equals(set.chunks()), "the order file [" + order.name() + "] does not list the"
                + " chunks of [" + set.name() + "]");
        List<Chunk> all = new ArrayList<>(order.chunks());
        List<PairIntermediateData> result = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            SortedSet<Chunk> part = new TreeSet<>(all.subList(all.size() * k / n, all.size() * (k + 1) / n));
            result.add(out(set.with(set.origins(), Selection.unit(k + 1, n), part,
                    Count.unknown("not recorded in the plan"), set.properties(),
                    madeFrom(List.of(set), Correspondence.SOME_DROPPED, Correspondence.ONE_TO_ONE))));
        }
        return result;
    }

    @Override
    public BunsetsuData bunsetsu(PairIntermediateData pairs, Llm llm) {
        use(pairs);
        // The LLM joins and splits sentences, and writes nothing for a page it fails on.
        return out(new BunsetsuData(pairs.origins(), pairs.purposes(), pairs.selection(), llm, pairs.chunks(),
                pairs.chunkCount(), pairs.properties(),
                madeFrom(List.of(pairs), Correspondence.ONE_TO_ONE, Correspondence.NOT_ONE_TO_ONE)));
    }

    @Override
    public DictFixedBunsetsuData dictfix(BunsetsuData bunsetsu) {
        use(bunsetsu);
        // A row that cannot be fixed is kept and marked "skip".
        return out(new DictFixedBunsetsuData(bunsetsu.origins(), bunsetsu.purposes(), bunsetsu.selection(),
                bunsetsu.llm(), bunsetsu.chunks(), bunsetsu.chunkCount(), bunsetsu.properties(),
                madeFrom(List.of(bunsetsu), Correspondence.ONE_TO_ONE, Correspondence.ONE_TO_ONE)));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends ChunkedData> T union(List<T> parts, Selection selection) {
        parts.forEach(this::use);
        T first = parts.get(0);
        SortedSet<Chunk> chunks = new TreeSet<>();
        Set<Origin> origins = EnumSet.noneOf(Origin.class);
        Set<Property> props = new HashSet<>(first.properties());
        long total = 0;
        boolean allKnown = true;
        for (T p : parts) {
            require(p.getClass() == first.getClass(),
                    "joins sets of different forms: [" + first.name() + "] and [" + p.name() + "]");
            require(p.purposes().equals(first.purposes()),
                    "joins sets of different purposes: [" + first.name() + "] and [" + p.name() + "]");
            require(p.llm() == first.llm(),
                    "joins sets written by different LLMs: [" + first.name() + "] and [" + p.name() + "]");
            Set<Chunk> overlap = new TreeSet<>(chunks);
            overlap.retainAll(p.chunks());
            require(overlap.isEmpty(), "[" + p.name() + "] shares " + overlap.size() + " chunks with the others");
            chunks.addAll(p.chunks());
            origins.addAll(p.origins());
            props.retainAll(p.properties());
            if (p.chunkCount() instanceof Count.Known k) {
                total += k.n();
            } else {
                allKnown = false;
            }
        }
        Count count = allKnown ? Count.known(total) : Count.unknown("a part is not recorded in the plan");
        return out((T) first.with(origins, selection, chunks, count, props,
                madeFrom(parts, Correspondence.ONE_TO_ONE, Correspondence.ONE_TO_ONE)));
    }

    @Override
    public ContextData context(DictFixedBunsetsuData fixed) {
        use(fixed);
        // The chunk name decides train, valid or test; "skip" rows drop and twin rows may be added.
        return out(new ContextData(fixed.origins(), fixed.purposes(), fixed.selection(), fixed.llm(),
                fixed.chunks(), fixed.chunkCount(), fixed.properties(),
                madeFrom(List.of(fixed), Correspondence.MANY_TO_ONE, Correspondence.NOT_ONE_TO_ONE)));
    }

    @Override
    public HintData hint(ContextData context, String dictionary) {
        use(context);
        if (dictionary == null) {
            undetermined("the dictionary whose words become hints is not named");
        }
        return out(new HintData(context.origins(), context.purposes(), context.selection(), context.llm(),
                context.chunks(), context.chunkCount(), context.properties(),
                madeFrom(List.of(context), Correspondence.ONE_TO_ONE, Correspondence.ONE_TO_ONE)));
    }

    @Override
    public Model train(String name, ContextData data, Set<EngineVersion> versions) {
        return trainOn(name, data, versions);
    }

    @Override
    public Model train(String name, HintData data, Set<EngineVersion> versions) {
        return trainOn(name, data, versions);
    }

    private Model trainOn(String name, ChunkedData data, Set<EngineVersion> versions) {
        use(data);
        require(!data.purposes().contains(Purpose.EVAL), "training data includes eval: " + data.name());
        return out(new Model(name, versions, data, current.id()));
    }

    @Override
    public Table evaluate(String name, List<Model> models, List<? extends ChunkedData> evals,
                          List<String> baselines) {
        models.forEach(this::use);
        evals.forEach(this::use);
        for (ChunkedData e : evals) {
            require(e.purposes().equals(Set.of(Purpose.EVAL)), "[" + e.name() + "] is not an eval set");
        }
        for (Model m : models) {
            // Not a type: a model trained on hint data must still be listed, and is measured on eval data of its form.
            ChunkedData e = evals.stream().filter(x -> x.getClass() == m.trainSet().getClass()).findFirst()
                    .orElse(null);
            require(e != null, "model [" + m.name() + "] learned from " + m.trainSet().form()
                    + " data, but no eval data of that form is given");
            if (e != null) {
                require(m.properties().contains(Property.noSameTextAs(e.pairs())), "model [" + m.name()
                        + "] may have learned sentences of [" + e.pairs().name() + "]");
            }
        }
        List<String> columns = new ArrayList<>();
        models.forEach(m -> columns.add(m.name()));
        columns.addAll(baselines);
        return out(new Table(name, columns, evals.stream().map(ChunkedData::name).toList(), current.id()));
    }

    @Override
    public Publication publish(Destination destination, List<Artifact> items) {
        items.forEach(this::use);
        for (Artifact a : items) {
            // Data written by Qwen3.8 is not published, from Wikipedia or from FineWeb-2.
            require(!(a instanceof ChunkedData d && d.llm() == Llm.QWEN38), "[" + a.name()
                    + "] was written by Qwen3.8, whose data is not published");
        }
        return out(new Publication(destination, items.stream().map(Artifact::name).toList(), current.id()));
    }

    @Override
    public Publication publishNextVersion(Publication previous, List<Artifact> items) {
        use(previous);
        Publication next = publish(previous.destination(), items);
        return next;
    }

    @Override
    public void checkSameChunkCount(ChunkedData made, ChunkedData reference) {
        use(made, reference);
        boolean a = made.chunkCount() instanceof Count.Known;
        boolean b = reference.chunkCount() instanceof Count.Known;
        if (a && b) {
            require(made.chunkCount().equals(reference.chunkCount()), "chunk count " + made.chunkCount()
                    + " of [" + made.name() + "] differs from " + reference.chunkCount() + " of ["
                    + reference.name() + "]");
        } else if (a != b) {
            undetermined("the check compares [" + made.name() + "] (" + made.chunkCount() + ") with ["
                    + reference.name() + "] made by " + reference.producedBy() + " (" + reference.chunkCount()
                    + "); one of the two is not fixed before running");
        }
    }

    /** The whole run as text. */
    public String report() {
        StringBuilder sb = new StringBuilder();
        sb.append("== Steps ==\n");
        for (StepRecord s : steps) {
            sb.append(s.id()).append(' ').append(s.what()).append('\n');
            s.inputs().forEach(x -> sb.append("    in : ").append(x).append('\n'));
            s.outputs().forEach(x -> sb.append("    out: ").append(x).append('\n'));
        }
        sb.append("\n== Steps each step waits for ==\n");
        Map<String, SortedSet<String>> ordered = new LinkedHashMap<>();
        steps.forEach(s -> {
            if (dependencies.containsKey(s.id())) {
                ordered.put(s.id(), dependencies.get(s.id()));
            }
        });
        ordered.forEach((k, v) -> sb.append(k).append(" <- ").append(v).append('\n'));
        sb.append("\n== Requirement violations (").append(violations.size()).append(") ==\n");
        violations.forEach(v -> sb.append("- ").append(v).append('\n'));
        sb.append("\n== Decisions the plan does not make (").append(undetermined.size()).append(") ==\n");
        undetermined.forEach(v -> sb.append("- ").append(v).append('\n'));
        return sb.toString();
    }
}
