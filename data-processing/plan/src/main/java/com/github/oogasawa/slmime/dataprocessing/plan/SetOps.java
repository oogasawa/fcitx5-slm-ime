package com.github.oogasawa.slmime.dataprocessing.plan;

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

    /** One step of the document as it was run. */
    public record StepRecord(String id, int docLine, String what, List<String> inputs, List<String> outputs) {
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
    public void step(String id, int docLine, String what) {
        current = new StepRecord(id, docLine, what, new ArrayList<>(), new ArrayList<>());
        steps.add(current);
    }

    @Override
    public void undetermined(String what) {
        undetermined.add(where() + what);
    }

    private String where() {
        return current.id() + " (line " + current.docLine() + "): ";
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

    @Override
    public ChunkSet extract(Origin origin) {
        int n = origin == Origin.WIKIPEDIA ? wikipediaChunks : finewebChunks;
        String prefix = origin == Origin.WIKIPEDIA ? "wiki_" : "fw_";
        SortedSet<String> ids = new TreeSet<>();
        for (int i = 0; i < n; i++) {
            ids.add(String.format("%s%07d", prefix, i));
        }
        Set<Property> props = origin == Origin.FINEWEB2 ? Set.of(Property.PAGE_IDS_KEPT) : Set.of();
        return out(new ChunkSet(EnumSet.of(origin), EnumSet.allOf(Purpose.class), Form.PAIR_INTERMEDIATE,
                Selection.ALL, null, null, ids, Count.unknown("not recorded in the document"), props,
                current.id()));
    }

    @Override
    public Split split(ChunkSet all) {
        use(all);
        require(all.form() == Form.PAIR_INTERMEDIATE, "split needs pair-intermediate data, got " + all.name());
        SortedSet<String> eval = new TreeSet<>();
        SortedSet<String> rest = new TreeSet<>();
        int i = 0;
        for (String c : all.chunks()) {
            (i++ % 20 == 0 ? eval : rest).add(c);
        }
        Count unknown = Count.unknown("not recorded in the document");
        ChunkSet e = new ChunkSet(all.origins(), EnumSet.of(Purpose.EVAL), all.form(), all.selection(),
                all.llm(), null, eval, unknown, all.properties(), current.id());
        ChunkSet t = new ChunkSet(all.origins(), EnumSet.of(Purpose.TRAIN, Purpose.VALID), all.form(),
                all.selection(), all.llm(), null, rest, unknown, all.properties(), current.id());
        out(e);
        out(t);
        return new Split(e, t);
    }

    @Override
    public ChunkSet fraction(ChunkSet trainValid, Count recordedChunks) {
        use(trainValid);
        SortedSet<String> picked = new TreeSet<>();
        int i = 0;
        for (String c : trainValid.chunks()) {
            if (i++ % 5 == 0) {
                picked.add(c);
            }
        }
        return out(trainValid.with(trainValid.form(), trainValid.llm(), Selection.FIFTH, picked,
                recordedChunks, trainValid.properties(), current.id()));
    }

    @Override
    public ChunkSet rest(ChunkSet trainValid, ChunkSet fifth) {
        use(trainValid, fifth);
        require(trainValid.chunks().containsAll(fifth.chunks()),
                "[" + fifth.name() + "] is not a part of [" + trainValid.name() + "]");
        SortedSet<String> r = new TreeSet<>(trainValid.chunks());
        r.removeAll(fifth.chunks());
        return out(trainValid.with(trainValid.form(), trainValid.llm(), Selection.REST_FOUR_FIFTHS, r,
                Count.unknown("not recorded in the document"), trainValid.properties(), current.id()));
    }

    @Override
    public ChunkSet dropSameText(ChunkSet train, List<ChunkSet> evals) {
        use(train);
        evals.forEach(this::use);
        Set<Property> props = new HashSet<>(train.properties());
        for (ChunkSet e : evals) {
            require(e.purposes().equals(Set.of(Purpose.EVAL)), "[" + e.name() + "] is not an eval set");
            require(e.form() == Form.PAIR_INTERMEDIATE,
                    "rows are compared with [" + e.name() + "], which is not pair-intermediate data");
            props.add(Property.noSameTextAs(e));
        }
        return out(train.with(train.form(), train.llm(), train.selection(), train.chunks(),
                Count.unknown("rows are removed; a chunk whose rows are all removed disappears"),
                props, current.id()));
    }

    @Override
    public List<ChunkSet> units(ChunkSet set, int n) {
        use(set);
        List<String> all = new ArrayList<>(set.chunks());
        List<ChunkSet> result = new ArrayList<>();
        for (int k = 0; k < n; k++) {
            SortedSet<String> part = new TreeSet<>(all.subList(all.size() * k / n, all.size() * (k + 1) / n));
            result.add(out(set.with(set.form(), set.llm(), Selection.unit(k + 1, n), part,
                    Count.unknown("not recorded in the document"), set.properties(), current.id())));
        }
        return result;
    }

    @Override
    public ChunkSet bunsetsu(ChunkSet pairs, Llm llm) {
        use(pairs);
        require(pairs.form() == Form.PAIR_INTERMEDIATE,
                "bunsetsu needs pair-intermediate data, got " + pairs.name());
        return out(pairs.with(Form.BUNSETSU, llm, pairs.selection(), pairs.chunks(), pairs.chunkCount(),
                pairs.properties(), current.id()));
    }

    @Override
    public ChunkSet dictfix(ChunkSet bunsetsu) {
        use(bunsetsu);
        require(bunsetsu.form() == Form.BUNSETSU, "dictfix needs bunsetsu data, got " + bunsetsu.name());
        return out(bunsetsu.with(Form.BUNSETSU_DICTFIX, bunsetsu.llm(), bunsetsu.selection(),
                bunsetsu.chunks(), bunsetsu.chunkCount(), bunsetsu.properties(), current.id()));
    }

    @Override
    public ChunkSet union(List<ChunkSet> parts, Selection selection) {
        parts.forEach(this::use);
        ChunkSet first = parts.get(0);
        SortedSet<String> chunks = new TreeSet<>();
        Set<Origin> origins = EnumSet.noneOf(Origin.class);
        Set<Property> props = new HashSet<>(first.properties());
        Llm llm = first.llm();
        long total = 0;
        boolean allKnown = true;
        for (ChunkSet p : parts) {
            require(p.form() == first.form(),
                    "joins sets of different forms: [" + first.name() + "] and [" + p.name() + "]");
            require(p.purposes().equals(first.purposes()),
                    "joins sets of different purposes: [" + first.name() + "] and [" + p.name() + "]");
            Set<String> overlap = new TreeSet<>(chunks);
            overlap.retainAll(p.chunks());
            require(overlap.isEmpty(), "[" + p.name() + "] shares " + overlap.size() + " chunks with the others");
            chunks.addAll(p.chunks());
            origins.addAll(p.origins());
            props.retainAll(p.properties());
            if (p.llm() != llm) {
                llm = null;
            }
            if (p.chunkCount() instanceof Count.Known k) {
                total += k.n();
            } else {
                allKnown = false;
            }
        }
        Count count = allKnown ? Count.known(total) : Count.unknown("a part is not recorded in the document");
        return out(new ChunkSet(origins, first.purposes(), first.form(), selection, llm, null, chunks, count,
                props, current.id()));
    }

    @Override
    public ChunkSet context(ChunkSet fixed) {
        use(fixed);
        require(fixed.form() == Form.BUNSETSU_DICTFIX,
                "context needs dictionary-fixed bunsetsu data, got " + fixed.name());
        return out(fixed.with(Form.CONTEXT, fixed.llm(), fixed.selection(), fixed.chunks(),
                fixed.chunkCount(), fixed.properties(), current.id()));
    }

    @Override
    public ChunkSet hint(ChunkSet context, String dictionary) {
        use(context);
        require(context.form() == Form.CONTEXT, "hint needs context data, got " + context.name());
        if (dictionary == null) {
            undetermined("the dictionary whose words become hints is not named");
        }
        return out(context.with(Form.HINT, context.llm(), context.selection(), context.chunks(),
                context.chunkCount(), context.properties(), current.id()));
    }

    @Override
    public Model train(String name, ChunkSet data, Set<EngineVersion> versions) {
        use(data);
        require(data.form() == Form.CONTEXT || data.form() == Form.HINT,
                "training needs context or hint data, got " + data.name());
        require(!data.purposes().contains(Purpose.EVAL), "training data includes eval: " + data.name());
        return out(new Model(name, versions, data.form(), data.name(), data.properties(), current.id()));
    }

    @Override
    public Table evaluate(String name, List<Model> models, List<ChunkSet> evals, List<String> baselines) {
        models.forEach(this::use);
        evals.forEach(this::use);
        for (ChunkSet e : evals) {
            require(e.purposes().equals(Set.of(Purpose.EVAL)), "[" + e.name() + "] is not an eval set");
            for (Model m : models) {
                require(m.trainedOn() == e.form(), "model [" + m.name() + "] learned from " + m.trainedOn().label
                        + " data, but is measured on [" + e.name() + "], which is " + e.form().label + " data");
                require(m.properties().contains(Property.noSameTextAs(e)), "model [" + m.name()
                        + "] may have learned sentences of [" + e.pairsName() + "]");
            }
        }
        List<String> columns = new ArrayList<>();
        models.forEach(m -> columns.add(m.name()));
        columns.addAll(baselines);
        return out(new Table(name, columns, evals.stream().map(ChunkSet::name).toList(), current.id()));
    }

    @Override
    public Publication publish(Destination destination, List<Artifact> items) {
        items.forEach(this::use);
        return out(new Publication(destination, items.stream().map(Artifact::name).toList(), current.id()));
    }

    @Override
    public void checkSameChunkCount(ChunkSet made, ChunkSet reference) {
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
            sb.append(s.id()).append(" (line ").append(s.docLine()).append(") ").append(s.what()).append('\n');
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
        sb.append("\n== Decisions the document does not make (").append(undetermined.size()).append(") ==\n");
        undetermined.forEach(v -> sb.append("- ").append(v).append('\n'));
        return sb.toString();
    }
}
