/**
 * The program that has a language model write the pairs of a reading and a sentence for the chunks of Wikipedia
 * text.
 *
 * <p>The entry class is {@link com.github.oogasawa.slmime.dataprocessing.pairs.MakePairs}, which is run from the
 * command line. Its input is the list of chunk files made by {@code WikiToChunks} of the {@code corpus} package,
 * and the chat completions URL, the model name and the number of workers of one or more servers; its output is one
 * pairs file {@code CHUNK_pairs.tsv} for each chunk, with the columns {@code hiragana}, {@code kanji}, {@code page}
 * and {@code source}.
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.pairs.ChunkList} hands out the chunks that are left,
 * {@link com.github.oogasawa.slmime.dataprocessing.pairs.ChunkMaker} makes the pairs of one chunk at a time,
 * {@link com.github.oogasawa.slmime.dataprocessing.pairs.OcrPages} reads the pages of a chunk,
 * {@link com.github.oogasawa.slmime.dataprocessing.pairs.VllmClient} asks the server to cut the sentences into bunsetsu
 * and to write their readings, {@link com.github.oogasawa.slmime.dataprocessing.pairs.BunsetsuCheck} checks the lines
 * the model wrote, and {@link com.github.oogasawa.slmime.dataprocessing.pairs.PairWriter} writes the pairs file.
 * {@link com.github.oogasawa.slmime.dataprocessing.pairs.ActionResult} is what the steps return.
 *
 * <p>The classes talk to a server over HTTP and write files; {@code ChunkList}, {@code ChunkMaker}, {@code OcrPages}
 * and {@code PairWriter} keep state and are run as actors, one thread at a time.
 */
package com.github.oogasawa.slmime.dataprocessing.pairs;
