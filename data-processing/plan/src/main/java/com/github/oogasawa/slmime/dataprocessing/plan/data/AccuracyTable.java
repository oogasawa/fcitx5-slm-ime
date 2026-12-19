package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * The table of the conversion accuracy on the benchmark test data, compared with Mozc and Anthy.
 *
 * @param file the path of the table; its place is not decided yet
 */
public record AccuracyTable(Path file) {
}
