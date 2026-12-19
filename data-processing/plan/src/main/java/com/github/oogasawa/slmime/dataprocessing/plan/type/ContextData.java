package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Form (5): one file per purpose, {@code train.tsv}, {@code valid.tsv} and {@code test.tsv};
 * one row per training example, with up to 100 characters of preceding text.
 */
public record ContextData(Set<Origin> origins, Set<Purpose> purposes, Selection selection, Llm llm,
        SortedSet<Chunk> chunks, Count chunkCount, Set<Property> properties, Derivation madeBy)
        implements ChunkedData {

    public static final String FORM = "context";

    public ContextData {
        chunks = new TreeSet<>(chunks);
    }

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public ContextData with(Set<Origin> origins, Selection selection, SortedSet<Chunk> chunks, Count chunkCount,
                     Set<Property> properties, Derivation madeBy) {
        return new ContextData(origins, purposes, selection, llm, chunks, chunkCount, properties, madeBy);
    }
}
