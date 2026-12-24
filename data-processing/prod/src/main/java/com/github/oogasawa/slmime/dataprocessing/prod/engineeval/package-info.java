/**
 * Runs the conversion engine on the sentences of a test set and scores the result.
 *
 * <p>{@link EngineEvaluation} starts {@code conversion-dump} processes on shards of the test sentences, collects
 * their output and writes a metrics file such as {@code strategy1-v2__test-A.sample1000.metrics.tsv} in one output
 * directory, together with the files it is made from. {@link EvaluateEngineOp} is the entry point.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.engineeval;

import com.github.oogasawa.slmime.dataprocessing.prod.EvaluateEngineOp;
