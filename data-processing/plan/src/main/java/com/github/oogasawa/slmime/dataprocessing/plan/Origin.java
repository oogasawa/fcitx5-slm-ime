package com.github.oogasawa.slmime.dataprocessing.plan;

/** Axis "origin" of the workflow document, section "data set overview". */
public enum Origin {
    WIKIPEDIA("Wikipedia"),
    FINEWEB2("FineWeb-2");

    public final String label;

    Origin(String label) {
        this.label = label;
    }
}
