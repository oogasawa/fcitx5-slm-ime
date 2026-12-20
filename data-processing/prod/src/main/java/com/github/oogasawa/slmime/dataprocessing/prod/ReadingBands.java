package com.github.oogasawa.slmime.dataprocessing.prod;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The counting that {@code accuracy-by-length} and {@code score-conversions} share: the bands of reading length,
 * the number of places to correct in one sentence, and the rounding of the printed numbers.
 *
 * <p>A band is a range of the reading length, counted in code points of the hiragana reading:
 * {@code 20-29}, {@code 30-39}, {@code 40-49}, {@code 50-59} and {@code 60+}. A reading under 20 code points
 * belongs to no band; it is counted only in the band {@code all}. The bands are computed from every row measured
 * (no sampling per band).
 *
 * <p>The number of places in one sentence is the number of non-{@code equal} opcodes of
 * {@code PySequenceMatcher.ofStrings(reference, output, false)}, i.e. the runs of differing characters, with the
 * {@code |} marks removed from both strings. A sentence with 0 places is clean.
 *
 * <p>Printed numbers are rounded half-even ({@link RoundingMode#HALF_EVEN}) to 2 decimals (error rates and places
 * per sentence) or 1 decimal (shares).
 */
public final class ReadingBands {

    private static final long[][] BANDS = {{20, 29}, {30, 39}, {40, 49}, {50, 59}, {60, 1_000_000_000L}};

    private ReadingBands() {
    }

    /** The number of bands (readings under 20 code points belong to none). */
    public static int count() {
        return BANDS.length;
    }

    /** The name of band {@code index}: {@code 20-29}, {@code 30-39}, {@code 40-49}, {@code 50-59} or {@code 60+}. */
    public static String label(int index) {
        return BANDS[index][1] > 100_000_000L ? BANDS[index][0] + "+" : BANDS[index][0] + "-" + BANDS[index][1];
    }

    /**
     * The band of a reading length given in code points.
     *
     * @return the index of the band, or -1 when the length is under 20
     */
    public static int bandOf(long length) {
        for (int i = 0; i < BANDS.length; i++) {
            if (BANDS[i][0] <= length && length <= BANDS[i][1]) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The number of opcodes other than {@code equal} that turn the reference into the output (Python:
     * {@code places()}). Both texts are given without the bunsetsu marks.
     */
    public static int places(String reference, String output) {
        int n = 0;
        for (PySequenceMatcher.Opcode op : PySequenceMatcher.ofStrings(reference, output, false).getOpcodes()) {
            if (!op.tag().equals("equal")) {
                n++;
            }
        }
        return n;
    }

    /** Python {@code format(x, '.Nf')}: the exact binary value rounded half to even. */
    public static String fixed(double x, int digits) {
        return new BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }
}
