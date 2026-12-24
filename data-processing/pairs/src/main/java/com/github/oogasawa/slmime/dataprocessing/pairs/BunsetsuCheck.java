// Copied from plugin-kana-kanji of Turing-workflow-plugins (https://github.com/scivicslab/Turing-workflow-plugins),
// commit 5fabd30, the version that made the training pairs of the releases (Apache License 2.0, the same author).
// Only the package, ActionResult (now in this package) and the headers for our own GPU broker were changed.
package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.util.Set;

/**
 * Checks on a line whose bunsetsu are separated by {@code |}.
 *
 * <p>A bunsetsu is one independent word with the particles and auxiliaries that follow it
 * ("現代の", "フォントでも、"). A segment made only of particles or punctuation means the
 * line was split into words instead, which teaches the model boundaries an IME never shows.
 * A plain POJO with no state, so it is safe to use from several threads. {@link VllmClient} uses it to accept or
 * reject the lines the language model wrote. For example, {@code 現代の|フォントでも} has no lone particle, while
 * {@code 現代|の|フォント} has one.</p>
 */
public final class BunsetsuCheck {

    /**
     * The particles that must not stand alone as a segment.
     *
     * <p>A segment that is only one of these means the line was split into words, not into bunsetsu. Chosen by
     * hand; no measurement is recorded.
     */
    private static final Set<String> PARTICLES = Set.of(
            "は", "が", "を", "に", "へ", "と", "で", "の", "も", "や", "か", "ね", "よ",
            "から", "まで", "より", "など", "だけ", "ばかり", "しか", "ので", "のに");

    /** The punctuation marks that are removed from the end of a segment before it is compared with the particles. */
    private static final String PUNCTUATION = "、。，．,.!?！？";

    /** Not used; the class only has static methods. */
    private BunsetsuCheck() {
    }

    /**
     * Counts the {@code |} of a line.
     *
     * @param line the line
     * @return the number of {@code |}
     */
    private static int count(String line) {
        int n = 0;
        for (int i = 0; i < line.length(); i++) {
            if (line.charAt(i) == '|') {
                n++;
            }
        }
        return n;
    }

    /**
     * Tells whether some segment is only particles or punctuation, so it should be part of the segment before it.
     *
     * <p>Blank segments are not counted.
     *
     * @param line a line whose segments are separated by {@code |}
     * @return true if a non-blank segment is empty after its trailing punctuation is removed, or is one of the
     *     particles
     */
    public static boolean hasLoneParticle(String line) {
        for (String segment : line.split("\\|", -1)) {
            String bare = stripPunctuation(segment.strip());
            if (segment.isBlank()) {
                continue;
            }
            if (bare.isEmpty() || PARTICLES.contains(bare)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tells whether both lines have the same number of {@code |}, so segment n of one answers segment n of the other.
     *
     * @param reading the line of readings
     * @param kanji the line of text with kanji
     * @return true if the numbers are equal
     */
    public static boolean sameBoundaryCount(String reading, String kanji) {
        return count(reading) == count(kanji);
    }

    /**
     * Removes the punctuation marks at the end of a segment.
     *
     * @param segment the segment
     * @return the segment without trailing marks of {@link #PUNCTUATION}
     */
    private static String stripPunctuation(String segment) {
        int end = segment.length();
        while (end > 0 && PUNCTUATION.indexOf(segment.charAt(end - 1)) >= 0) {
            end--;
        }
        return segment.substring(0, end);
    }
}
