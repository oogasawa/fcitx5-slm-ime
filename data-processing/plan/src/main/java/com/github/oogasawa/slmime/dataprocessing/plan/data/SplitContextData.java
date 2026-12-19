package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * Form (5), the context data, split by purpose into three files. Each row has the preceding context in front of a row
 * of the dictionary-fixed bunsetsu data.
 *
 * @param training      the training data, such as {@code ROOT/wikipedia/5-context/strategy1-train.tsv}
 * @param trainingLoss  the training-loss data, such as {@code ROOT/wikipedia/5-context/strategy1-valid.tsv}
 * @param benchmarkTest the benchmark test data, such as {@code ROOT/wikipedia/5-context/strategy1-eval.tsv}
 */
public record SplitContextData(Path training, Path trainingLoss, Path benchmarkTest) {
}
