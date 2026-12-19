package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * Form (3): one file per chunk, {@code <chunk>_pairs.tsv}; one row per line the LLM wrote,
 * with readings and bunsetsu boundaries.
 */
public record BunsetsuData(Set<Origin> origins, Set<Purpose> purposes, Selection selection, Llm llm,
        SortedSet<Chunk> chunks, Count chunkCount, Set<Property> properties, Derivation madeBy)
        implements ChunkedData {

    public static final String FORM = "bunsetsu";

    public BunsetsuData {
        chunks = new TreeSet<>(chunks);
    }

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public BunsetsuData with(Set<Origin> origins, Selection selection, SortedSet<Chunk> chunks, Count chunkCount,
                     Set<Property> properties, Derivation madeBy) {
        return new BunsetsuData(origins, purposes, selection, llm, chunks, chunkCount, properties, madeBy);
    }
}
