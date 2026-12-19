package com.github.oogasawa.slmime.dataprocessing.plan.type;

/**
 * One pair-intermediate file, {@code wiki_%07d.tsv} or {@code fw_%07d.tsv}. It is also the unit of one
 * bunsetsu job and the unit that decides train, valid or test. Its name stays in the bunsetsu file
 * names; context data keeps it only to choose the split.
 */
public record Chunk(Origin origin, String name) implements Comparable<Chunk> {

    @Override
    public int compareTo(Chunk other) {
        return name.compareTo(other.name);
    }
}
