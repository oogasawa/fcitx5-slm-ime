package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** The chunks still to be made into pairs, handed out one at a time. A chunk whose pairs are there is left out. */
public class ChunkList {

    private final Deque<Path> left = new ArrayDeque<>();

    /** The chunks whose pairs, at {@code pairsOf.apply(chunk)}, are not there. */
    public ChunkList(List<Path> chunks, Function<Path, Path> pairsOf) {
        for (Path chunk : chunks) {
            if (!Files.exists(pairsOf.apply(chunk))) {
                left.add(chunk);
            }
        }
    }

    /** Takes the next chunk out of the list; empty when the list is empty. */
    public Optional<Path> next() {
        return Optional.ofNullable(left.poll());
    }

    /** The number of chunks left. */
    public int size() {
        return left.size();
    }
}
