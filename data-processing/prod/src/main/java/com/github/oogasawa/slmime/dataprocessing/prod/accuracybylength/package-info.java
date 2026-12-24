/**
 * Python-compatible text helpers for the accuracy-by-length report.
 *
 * <p>The only class, {@link PyText}, folds the text of two systems to the same form (NFKC and a small table of
 * punctuation), pads text by code points and reads a file as Python's text mode does. It is used by
 * {@link AccuracyByLengthOp}, {@link EngineRequestsOp} and {@link ScoreConversionsOp}, which read and write
 * tab-separated files of sentences and conversion results.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength;

import com.github.oogasawa.slmime.dataprocessing.prod.AccuracyByLengthOp;
import com.github.oogasawa.slmime.dataprocessing.prod.EngineRequestsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.ScoreConversionsOp;
