package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * The weight file that SLM-IME reads, converted from a {@link Checkpoint}.
 *
 * @param file the path of the weight file; its place is not decided yet
 */
public record WeightFile(Path file) {
}
