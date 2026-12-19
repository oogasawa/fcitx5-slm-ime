package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;
import java.util.List;

/**
 * Form (2), the hiragana-kanji pair intermediate data: a set of chunk files whose reading column is empty.
 *
 * @param chunks the paths of the chunk files, such as {@code ROOT/wikipedia/2-pair-intermediate/wiki_0000010.tsv}
 */
public record PairIntermediateChunks(List<Path> chunks) {
}
