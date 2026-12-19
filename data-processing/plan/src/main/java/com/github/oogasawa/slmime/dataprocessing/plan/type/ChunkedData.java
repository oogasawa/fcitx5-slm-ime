package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.Set;
import java.util.SortedSet;
import java.util.stream.Collectors;

/**
 * A dataset of the forms (2) to (6), whose rows come from chunks.
 * Forms (2) to (4) have one file per chunk; forms (5) and (6) have one file per purpose.
 */
public sealed interface ChunkedData extends Dataset
        permits PairIntermediateData, BunsetsuData, DictFixedBunsetsuData, ContextData, HintData {

    Set<Origin> origins();

    Set<Purpose> purposes();

    Selection selection();

    /** The LLM that wrote the bunsetsu data; null for pair-intermediate data. */
    Llm llm();

    /** The chunks the rows came from; used only to compute unions, differences and overlaps. */
    SortedSet<Chunk> chunks();

    /** The number of chunks, as recorded in the plan. */
    Count chunkCount();

    Set<Property> properties();

    /** A dataset of the same class, purposes and LLM, with the given files and derivation. */
    ChunkedData with(Set<Origin> origins, Selection selection, SortedSet<Chunk> chunks, Count chunkCount,
                     Set<Property> properties, Derivation madeBy);

    /** The first pair-intermediate data this dataset was made from, or itself. */
    default PairIntermediateData pairs() {
        Dataset d = this;
        while (true) {
            if (d instanceof PairIntermediateData p) {
                return p;
            }
            d = d.madeBy().from().get(0);
        }
    }

    @Override
    default String name() {
        String o = origins().stream().sorted().map(x -> x.label).collect(Collectors.joining("+"));
        Set<Purpose> p = purposes();
        String ps = p.equals(Set.of(Purpose.EVAL)) ? "eval"
                : p.equals(Set.of(Purpose.TRAIN, Purpose.VALID)) ? "train/valid"
                : p.equals(Set.of(Purpose.TRAIN, Purpose.VALID, Purpose.EVAL)) ? "train/valid/eval"
                : p.toString();
        String l = llm() == null ? "" : " (" + llm().label + ")";
        String s = selection().label().isEmpty() ? "" : ", " + selection().label();
        return o + ", " + ps + ", " + form() + l + s;
    }

    @Override
    default String describe() {
        return name() + " | chunks: " + chunkCount() + " | " + properties().stream()
                .map(Property::text).sorted().collect(Collectors.joining(", "))
                + " | " + madeBy();
    }
}
