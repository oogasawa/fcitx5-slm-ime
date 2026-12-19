package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Form (2): one file per chunk, {@code <chunk>.tsv}; one row per sentence, with the reading still empty.
 */
public record PairIntermediateData(Set<Origin> origins, Set<Purpose> purposes, Selection selection,
        SortedSet<Chunk> chunks, Count chunkCount, Set<Property> properties, Derivation madeBy)
        implements ChunkedData {

    public static final String FORM = "hiragana-kanji pair intermediate";

    public PairIntermediateData {
        chunks = new TreeSet<>(chunks);
    }

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public Llm llm() {
        return null;
    }

    @Override
    public PairIntermediateData with(Set<Origin> origins, Selection selection, SortedSet<Chunk> chunks, Count chunkCount,
                     Set<Property> properties, Derivation madeBy) {
        return new PairIntermediateData(origins, purposes, selection, chunks, chunkCount, properties, madeBy);
    }
}
