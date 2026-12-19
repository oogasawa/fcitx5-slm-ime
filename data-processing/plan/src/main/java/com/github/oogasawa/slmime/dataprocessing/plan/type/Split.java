package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** The result of dividing pair-intermediate data by chunk into an eval set and a train/valid set. */
public record Split(PairIntermediateData eval, PairIntermediateData trainValid) {
}
