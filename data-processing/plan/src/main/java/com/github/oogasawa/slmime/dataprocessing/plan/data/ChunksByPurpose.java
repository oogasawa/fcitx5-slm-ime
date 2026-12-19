package com.github.oogasawa.slmime.dataprocessing.plan.data;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/**
 * Chunks of one form, sorted by name and split by purpose.
 *
 * @param training      the chunks of the training data, in the order of their names
 * @param trainingLoss  the chunks of the training-loss data, in the order of their names
 * @param benchmarkTest the chunks of the benchmark test data, in the order of their names
 */
public record ChunksByPurpose(List<Path> training, List<Path> trainingLoss, List<Path> benchmarkTest) {

    /**
     * Sorts chunks by name and splits them by purpose.
     *
     * @param chunks    the chunks
     * @param purposeOf gives the purpose of a chunk: {@link Purpose#TRAIN}, {@link Purpose#VALID} or
     *                  {@link Purpose#EVAL}
     * @return the chunks split by purpose
     * @throws IllegalArgumentException if {@code purposeOf} gives {@link Purpose#ALL}
     */
    public static ChunksByPurpose of(Collection<Path> chunks, Function<Path, Purpose> purposeOf) {
        List<Path> sorted = new ArrayList<>(chunks);
        sorted.sort(null);
        List<Path> training = new ArrayList<>();
        List<Path> trainingLoss = new ArrayList<>();
        List<Path> benchmarkTest = new ArrayList<>();
        for (Path chunk : sorted) {
            switch (purposeOf.apply(chunk)) {
                case TRAIN -> training.add(chunk);
                case VALID -> trainingLoss.add(chunk);
                case EVAL -> benchmarkTest.add(chunk);
                case ALL -> throw new IllegalArgumentException("A chunk has no single purpose: " + chunk);
            }
        }
        return new ChunksByPurpose(List.copyOf(training), List.copyOf(trainingLoss), List.copyOf(benchmarkTest));
    }
}
