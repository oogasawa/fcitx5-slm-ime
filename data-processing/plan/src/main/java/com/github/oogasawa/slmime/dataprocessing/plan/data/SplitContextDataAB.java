package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * The context data of strategy 2, split by purpose. Strategy 2 has two benchmark test data: test-A of Wikipedia and
 * test-B of FineWeb-2.
 *
 * @param training       the training data, of Wikipedia and FineWeb-2
 * @param trainingLoss   the training-loss data, of Wikipedia and FineWeb-2
 * @param benchmarkTestA the benchmark test data of Wikipedia, made from test-A
 * @param benchmarkTestB the benchmark test data of FineWeb-2, made from test-B
 */
public record SplitContextDataAB(Path training, Path trainingLoss, Path benchmarkTestA, Path benchmarkTestB) {
}
