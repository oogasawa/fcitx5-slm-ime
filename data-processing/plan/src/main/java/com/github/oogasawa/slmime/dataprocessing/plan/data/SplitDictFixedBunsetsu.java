package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * Form (4), the dictionary-fixed bunsetsu data, split by purpose into three files.
 *
 * @param training      the training data, such as {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-train.tsv}
 * @param trainingLoss  the training-loss data, such as {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-valid.tsv}
 * @param benchmarkTest the benchmark test data, such as {@code ROOT/wikipedia/4-dict-fixed-bunsetsu/strategy1-eval.tsv}
 */
public record SplitDictFixedBunsetsu(Path training, Path trainingLoss, Path benchmarkTest) {
}
