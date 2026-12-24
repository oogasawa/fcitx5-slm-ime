/**
 * Builds the training data that has the text before the cursor.
 *
 * <p>{@link ContextDataBuilder} reads the {@code *_pairs.tsv} files of the chunks (reading and kanji text, with
 * {@code |} between bunsetsu) and writes {@code train.tsv}, {@code valid.tsv} and {@code test.tsv}. Each output row
 * is the text before the cursor, a separator character, the reading, a tab and the kanji text. The split of a chunk
 * and every random choice are made from the CRC-32 of the chunk name, so that a second run gives the same files.
 * {@link BuildContextDataOp} is the entry point.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata;

import com.github.oogasawa.slmime.dataprocessing.prod.BuildContextDataOp;
