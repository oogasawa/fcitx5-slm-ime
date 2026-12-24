/**
 * The files that the strategies make and read, one type for each form of the data: the dump of Wikipedia, the
 * dictionaries for the readings, the chunks of the hiragana-kanji pair intermediate data, the bunsetsu data, the
 * bunsetsu data fixed with the dictionaries, the training, loss and benchmark data with their context, the weight file
 * and the accuracy table.
 *
 * <p>The types follow the steps of "Strategy1の作業手順" and "Strategy2の作業手順": a type is the result of a
 * step, and the {@code ensureAt} methods make sure that the input of a step is on the local disk.</p>
 */
package com.github.oogasawa.slmime.dataprocessing.plan.data;
