package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import java.util.List;

/** A morphological analyzer in split mode C. Offsets are UTF-16 indexes into the analyzed sentence. */
public interface Segmenter {

    /** One morpheme: [begin, end) of the sentence, its surface and its reading form (katakana). */
    record Token(int begin, int end, String surface, String readingForm) {
    }

    /**
     * Splits a sentence into morphemes.
     *
     * @param sentence the sentence
     * @return the morphemes in order
     */
    List<Token> tokenize(String sentence);
}
