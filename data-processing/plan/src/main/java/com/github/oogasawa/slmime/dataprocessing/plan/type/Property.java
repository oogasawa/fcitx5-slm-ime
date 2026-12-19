package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** A property a step guarantees for its output and a later step may require. */
public record Property(String text) {

    /** No row has the same sentence as a row of the given eval set. */
    public static Property noSameTextAs(PairIntermediateData eval) {
        return new Property("no same text as [" + eval.name() + "]");
    }

    /** Each sentence keeps the id of the web page it came from. */
    public static final Property PAGE_IDS_KEPT = new Property("page ids kept");
}
