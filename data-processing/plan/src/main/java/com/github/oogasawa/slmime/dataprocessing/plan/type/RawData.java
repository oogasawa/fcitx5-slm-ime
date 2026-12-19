package com.github.oogasawa.slmime.dataprocessing.plan.type;

/**
 * Form (1): the Wikipedia dump, or the FineWeb-2 parquet files, as downloaded.
 * {@code edition} says which dump or snapshot it is, so that a rerun reads the same bytes; it is empty when the
 * plan does not fix one.
 */
public record RawData(Origin origin, String edition, Derivation madeBy) implements Dataset {

    public static final String FORM = "raw";

    public RawData {
        edition = edition == null ? "" : edition;
    }

    @Override
    public String form() {
        return FORM;
    }

    @Override
    public String name() {
        return origin.label + (edition.isEmpty() ? "" : " " + edition) + ", " + FORM;
    }
}
