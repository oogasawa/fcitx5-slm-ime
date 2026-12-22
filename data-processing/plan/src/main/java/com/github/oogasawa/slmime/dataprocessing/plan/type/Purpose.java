package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** Axis "purpose" of the data sets: (1) train (2) valid (3) eval (4) all, the whole set they are taken from. */
public enum Purpose {
    /** The data the model is trained on. */
    TRAIN,
    /** The data the loss is measured on during training. */
    VALID,
    /** The data the finished model is evaluated on. */
    EVAL,
    /** The whole set the other three are taken from. */
    ALL
}
