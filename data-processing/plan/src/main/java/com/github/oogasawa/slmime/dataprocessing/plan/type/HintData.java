package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Form (6): the files and rows of the context data, with dictionary words that match the typed
 * hiragana put in front of each example.
 */
public record HintData(Set<Origin> origins, Set<Purpose> purposes, Selection selection, Llm llm,
        SortedSet<Chunk> chunks, Count chunkCount, Set<Property> properties, Derivation madeBy)
        implements ChunkedData {

    public static final String FORM = "hint";

    public HintData {
        chunks = new TreeSet<>(chunks);
    }

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public HintData with(Set<Origin> origins, Selection selection, SortedSet<Chunk> chunks, Count chunkCount,
                     Set<Property> properties, Derivation madeBy) {
        return new HintData(origins, purposes, selection, llm, chunks, chunkCount, properties, madeBy);
    }
}
