/**
 * Python-compatible file reading and writing, and string ordering, for the preparation of evaluation data.
 *
 * <p>The only class, {@link PyText}, reads and writes UTF-8 files strictly with Python's newline rules, and
 * compares strings by code point as Python sorts them. It is used by {@link DropEvalSentencesOp},
 * {@link MakeCutTestsOp} and {@link SplitEvalOp}.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.evalprep;

import com.github.oogasawa.slmime.dataprocessing.prod.DropEvalSentencesOp;
import com.github.oogasawa.slmime.dataprocessing.prod.MakeCutTestsOp;
import com.github.oogasawa.slmime.dataprocessing.prod.SplitEvalOp;
