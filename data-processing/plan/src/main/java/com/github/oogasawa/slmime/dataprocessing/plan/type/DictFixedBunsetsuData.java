package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Form (4): the files and rows of the bunsetsu data, with obvious reading errors fixed by the dictionary.
 * A row that cannot be fixed is kept and marked {@code skip}.
 */
public record DictFixedBunsetsuData(Set<Origin> origins, Set<Purpose> purposes, Selection selection, Llm llm,
        SortedSet<Chunk> chunks, Count chunkCount, Set<Property> properties, Derivation madeBy)
        implements ChunkedData {

    public static final String FORM = "dictionary-fixed bunsetsu";

    public DictFixedBunsetsuData {
        chunks = new TreeSet<>(chunks);
    }

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public DictFixedBunsetsuData with(Set<Origin> origins, Selection selection, SortedSet<Chunk> chunks, Count chunkCount,
                     Set<Property> properties, Derivation madeBy) {
        return new DictFixedBunsetsuData(origins, purposes, selection, llm, chunks, chunkCount, properties, madeBy);
    }
}
