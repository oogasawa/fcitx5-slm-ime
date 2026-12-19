package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** Axis "origin" of the data sets. */
public enum Origin {
    WIKIPEDIA("Wikipedia"),
    FINEWEB2("FineWeb-2");

    public final String label;

    Origin(String label) {
        this.label = label;
    }
}
