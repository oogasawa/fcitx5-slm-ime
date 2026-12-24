/**
 * The three strategies that make a model of SLM-IME: the order of their steps, their settings, and the runs that
 * measure the models.
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.StrategyMain} is the entry point of the runnable
 * jar of the module plan. {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy1},
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy2} and
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy3} have one method for each step of the
 * work procedure of the strategy. {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy1Hint}
 * trains the model of strategy 1 with dictionary hints,
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.HintCompatibility} measures how hints change the
 * conversions of the engine, and {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.ZenzAloneRunner}
 * and {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.ZenzaiPodRunner} run the systems that the
 * models are compared with. The places of the files are given by
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.WikipediaDataLayout},
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.Fineweb2DataLayout},
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.Strategy2DataLayout} and
 * {@link com.github.oogasawa.slmime.dataprocessing.plan.strategy.DictionaryLayout}.</p>
 *
 * <p>Inputs: the dump of the Japanese Wikipedia, samples of FineWeb-2, reading dictionaries and the bunsetsu data
 * that language models write. Outputs: context data, hint data, checkpoints, weight files and tables of accuracy,
 * under a root directory, by default {@code ~/kkime_termdict}.</p>
 */
package com.github.oogasawa.slmime.dataprocessing.plan.strategy;
