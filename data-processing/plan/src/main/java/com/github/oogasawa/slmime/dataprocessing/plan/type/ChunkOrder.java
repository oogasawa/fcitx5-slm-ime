package com.github.oogasawa.slmime.dataprocessing.plan.type;

import java.util.SortedSet;
import java.util.TreeSet;

/** The file (for example {@code order_pod.txt}) that fixes the order of the chunks of a set; units are cut along it. */
public record ChunkOrder(PairIntermediateData of, SortedSet<Chunk> chunks, String producedBy) implements Artifact {

    public ChunkOrder {
        chunks = new TreeSet<>(chunks);
    }

    @Override
    public String name() {
        return "chunk order of [" + of.name() + "]";
    }
}
