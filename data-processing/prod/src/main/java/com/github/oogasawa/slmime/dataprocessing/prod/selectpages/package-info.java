/**
 * Java versions of {@code select_pages.py} and {@code make_chunks.py}: they sample pages of the Japanese part of
 * FineWeb-2 and write them as chunk files.
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.prod.selectpages.MakeChunks} samples the data set into chunk
 * files and {@link com.github.oogasawa.slmime.dataprocessing.prod.selectpages.SelectPages} selects pages by the length
 * of their readings. The data comes through a
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.selectpages.DatasetSource}, a local directory or the public
 * Hugging Face server, and
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.selectpages.ParquetStrings} reads the Parquet files without
 * Hadoop. {@link com.github.oogasawa.slmime.dataprocessing.prod.selectpages.ChunkText} judges sentences and
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.selectpages.PyText} reproduces the text handling of Python, so
 * that the output is byte for byte the output of the Python programs.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;
