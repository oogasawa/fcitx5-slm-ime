package com.github.oogasawa.slmime.dataprocessing.plan.type;

/** Which part of a set was selected (the "1/5", "remaining 4/5" and units of the plan). */
public record Selection(String label) {
    public static final Selection ALL = new Selection("");
    public static final Selection FIFTH = new Selection("1/5");
    public static final Selection REST_FOUR_FIFTHS = new Selection("remaining 4/5");

    public static Selection unit(int k, int n) {
        return new Selection("unit " + k + "/" + n);
    }
}
