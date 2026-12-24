/**
 * The data processing operations that make and check the training and benchmark data of the kana-kanji conversion
 * model, most of them ports of Python programs: splitting off evaluation data, cleaning readings, building context
 * data, selecting FineWeb-2 pages, and measuring the engine, Mozc and Anthy.
 *
 * <p>The entry class is {@link com.github.oogasawa.slmime.dataprocessing.prod.Main}, run as
 * {@code java -jar prod-VERSION-shaded.jar OPERATION ARGUMENTS...}; every operation implements
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.Operation}. The inputs are mostly tab-separated text files of
 * readings and conversions (dictionaries and dataset files for some operations), and the outputs are text files of
 * the same kind, request files for the engine and metrics tables. The work of the larger operations is in the
 * subpackages.
 */
package com.github.oogasawa.slmime.dataprocessing.prod;
