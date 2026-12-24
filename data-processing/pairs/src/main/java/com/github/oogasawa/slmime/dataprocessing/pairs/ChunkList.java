package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * The chunks still to be made into pairs, handed out one at a time. A chunk whose pairs are there is left out.
 *
 * <p>It is made and used by {@link MakePairs}, so that a run that is started again does the chunks that are left.
 * The list is not thread-safe; one thread takes the chunks and hands them out.
 */
public class ChunkList {

    /** The chunks not yet handed out, in the order they were given. */
    private final Deque<Path> left = new ArrayDeque<>();

    /**
     * Makes the list of the chunks whose pairs, at {@code pairsOf.apply(chunk)}, are not there.
     *
     * <p>It looks at the file system once for each chunk.
     *
     * @param chunks the chunk files, in the order they are to be made
     * @param pairsOf gives the path of the pairs file of a chunk
     */
    public ChunkList(List<Path> chunks, Function<Path, Path> pairsOf) {
        for (Path chunk : chunks) {
            if (!Files.exists(pairsOf.apply(chunk))) {
                left.add(chunk);
            }
        }
    }

    /**
     * Takes the next chunk out of the list.
     *
     * @return the next chunk; empty when the list is empty
     */
    public Optional<Path> next() {
        return Optional.ofNullable(left.poll());
    }

    /**
     * Returns the number of chunks left.
     *
     * @return the number of chunks not yet handed out
     */
    public int size() {
        return left.size();
    }
}
