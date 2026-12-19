package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * The dictionary-fixed bunsetsu data of strategy 2, split by purpose. Strategy 2 has two benchmark test data:
 * test-A of Wikipedia and test-B of FineWeb-2.
 *
 * @param training       the training data, of Wikipedia and FineWeb-2
 * @param trainingLoss   the training-loss data, of Wikipedia and FineWeb-2
 * @param benchmarkTestA the benchmark test data of Wikipedia, test-A
 * @param benchmarkTestB the benchmark test data of FineWeb-2, test-B
 */
public record SplitDictFixedBunsetsuAB(Path training, Path trainingLoss, Path benchmarkTestA, Path benchmarkTestB) {
}
