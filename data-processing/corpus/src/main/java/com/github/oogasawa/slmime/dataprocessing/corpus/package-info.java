/**
 * Tools that turn the Japanese Wikipedia dump and the JMdict dictionaries into the text and the readings that the
 * training data is made from.
 *
 * <p>The entry classes are command-line tools with a {@code main} method, run by hand or from the scripts of the
 * data processing. The main line is: {@link com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor}
 * reads the {@code .bz2} dump and writes {@code title TAB paragraph} lines;
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks} cuts those lines into chunk files for the
 * language model; {@link com.github.oogasawa.slmime.dataprocessing.corpus.WikiTermDict} and
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.JmdictPairs} make the term dictionary and the reading pairs;
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.ReadingCheck} checks the readings of the model against the
 * dictionaries; and {@link com.github.oogasawa.slmime.dataprocessing.corpus.AddWikiTitle} adds the article title to
 * each pair for publication. {@link com.github.oogasawa.slmime.dataprocessing.corpus.RawPeek},
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.RawFirstArticle},
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.DictLook},
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.JmdictLook},
 * and {@link com.github.oogasawa.slmime.dataprocessing.corpus.KanjiLook} are small tools to look at the inputs;
 * {@link com.github.oogasawa.slmime.dataprocessing.corpus.Decompose} is a prototype that splits compound words.
 *
 * <p>The inputs are the Wikipedia XML dump, the JMdict and JMnedict files, and the pair files of the
 * {@code pairs} package; the outputs are text files in tab-separated form. The classes keep no state outside a run
 * and do not talk to a network, except {@link com.github.oogasawa.slmime.dataprocessing.corpus.JmdictPairs}, which
 * downloads the dictionaries.
 */
package com.github.oogasawa.slmime.dataprocessing.corpus;
