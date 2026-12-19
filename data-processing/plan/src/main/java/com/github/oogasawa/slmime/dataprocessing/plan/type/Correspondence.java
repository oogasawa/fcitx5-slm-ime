package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** How the units (files or rows) of the datasets a step reads correspond to those of the dataset it writes. */
public enum Correspondence {
    /** Every input unit has exactly one output unit. */
    ONE_TO_ONE,
    /** Every output unit comes from one input unit; some input units have none. */
    SOME_DROPPED,
    /** One input unit becomes many output units. */
    ONE_TO_MANY,
    /** Many input units become one output unit. */
    MANY_TO_ONE,
    /** Units do not correspond one to one, and some may have no counterpart. */
    NOT_ONE_TO_ONE
}
