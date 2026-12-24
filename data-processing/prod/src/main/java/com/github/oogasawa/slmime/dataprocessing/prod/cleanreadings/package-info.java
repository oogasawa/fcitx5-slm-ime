/**
 * Cleans the readings of the pairs files by checking each reading against the kanji text.
 *
 * <p>{@link ReadingCleaner} reads a pairs file and, for each row, uses {@link Checker} (readings of KANJIDIC2 and a
 * word table) to test whether each bunsetsu reading is possible for its text. A bad reading is replaced by the
 * reading that a {@link Segmenter} (implemented by {@link SudachiSegmenter}) gives, or the row is marked
 * {@code skip}. The output is a pairs file and a list of the changes. {@link CleanReadingsOp} is the entry point.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp;
