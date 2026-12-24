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
    /**
     * The bands of reading length as inclusive ranges of code points, from 20 in steps of ten. The last upper bound,
     * 1000000000, stands for "no upper limit" (see {@link #label(int)}).
     * Chosen by hand; no measurement is recorded.
     */
    private static final long[][] BANDS = {{20, 29}, {30, 39}, {40, 49}, {50, 59}, {60, 1_000_000_000L}};

    /** Prevents instantiation; the class only has static members. */
    private ReadingBands() {
    }

    /**
     * Returns the band of a reading length given in code points.
     *
     * @param length the number of code points of the hiragana reading
     * @return the index of the band, from 0 to {@code count() - 1}; -1 when the length is under 20 (or above the upper
     *         bound of the last band)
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
     * Returns the number of bands; readings under 20 code points belong to none.
     *
     * @return the number of bands
     */
    public static int count() {
        return BANDS.length;
    }

    /**
     * Formats a number as Python {@code format(x, '.Nf')} does: the exact binary value rounded half to even.
     *
     * @param x      the value; it must be finite
     * @param digits the number of digits after the decimal point, 0 or more
     * @return the formatted number
     * @throws NumberFormatException when {@code x} is infinite or not a number
     */
    public static String fixed(double x, int digits) {
        return new BigDecimal(x).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }

    /**
     * Returns the name of a band: {@code 20-29}, {@code 30-39}, {@code 40-49}, {@code 50-59} or {@code 60+}.
     *
     * @param index the band index, from 0 to {@code count() - 1}
     * @return the name; a band whose upper bound is above 100000000 is written as its lower bound followed by "+"
     * @throws ArrayIndexOutOfBoundsException when the index is outside the bands
     */
    public static String label(int index) {
        return BANDS[index][1] > 100_000_000L ? BANDS[index][0] + "+" : BANDS[index][0] + "-" + BANDS[index][1];
    }

    /**
     * Counts the places to correct: the opcodes other than {@code equal} that turn the reference into the output
     * (Python: {@code places()}). The caller removes the bunsetsu marks from both texts.
     *
     * @param reference the correct text
     * @param output    the converted text
     * @return the number of runs of differing code points; 0 when the texts are equal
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
}
