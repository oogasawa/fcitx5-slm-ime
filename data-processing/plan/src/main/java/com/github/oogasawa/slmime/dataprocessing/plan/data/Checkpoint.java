package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * The checkpoint written by the training: the weights of the epoch with the lowest training loss.
 *
 * @param file the path of the checkpoint file; its place is not decided yet
 */
public record Checkpoint(Path file) {
}
