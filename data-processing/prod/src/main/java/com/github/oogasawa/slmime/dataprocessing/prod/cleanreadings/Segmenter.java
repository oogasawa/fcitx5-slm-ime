package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import java.util.List;

/** A morphological analyzer in split mode C. Offsets are UTF-16 indexes into the analyzed sentence. */
public interface Segmenter {
    /**
     * Splits a sentence into morphemes.
     *
     * @param sentence the sentence
     * @return the morphemes in order
     */
    List<Token> tokenize(String sentence);

    /**
     * One morpheme: [begin, end) of the sentence, its surface and its reading form (katakana).
     *
     * @param begin the UTF-16 index where the morpheme starts
     * @param end the UTF-16 index after its last character
     * @param surface the text of the morpheme
     * @param readingForm the reading in katakana
     */
    record Token(int begin, int end, String surface, String readingForm) {
    }
}
