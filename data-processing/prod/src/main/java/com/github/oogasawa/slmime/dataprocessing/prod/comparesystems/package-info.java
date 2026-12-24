/**
 * Ports of the Python programs that compare the conversion of the model with Mozc and Anthy:
 * {@code compare_systems.py}, {@code compare_cut.py}, {@code eval_mozc.py} and {@code eval_anthy.py}.
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Comparison} and
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.EvalTsv} hold the programs.
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.MozcClient} (with {@code Libc} and {@code Pb})
 * and {@link com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Anthy} reach the two systems, and
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Py} reproduces the Python built-ins so that
 * the numbers and the text printed are the same as those of the Python programs. Mozc is reached through its Unix
 * socket and Anthy through its shared library, both with the Foreign Function and Memory API of Java.
 */
package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;
