package com.github.oogasawa.slmime.dataprocessing.plan;

/** The result of dividing a set by chunk into an eval set and a train/valid set. */
public record Split(ChunkSet eval, ChunkSet trainValid) {
}
