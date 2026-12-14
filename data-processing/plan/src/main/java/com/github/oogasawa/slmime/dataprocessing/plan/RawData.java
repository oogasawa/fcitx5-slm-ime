package com.github.oogasawa.slmime.dataprocessing.plan;

/** Form (1): the Wikipedia dump, or the FineWeb-2 parquet files, as downloaded. */
public record RawData(Origin origin, Derivation madeBy) implements Dataset {

    public static final String FORM = "raw";

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public String name() {
        return origin.label + ", " + FORM;
    }
}
