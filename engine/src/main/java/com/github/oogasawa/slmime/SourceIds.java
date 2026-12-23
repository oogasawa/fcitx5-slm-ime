package com.github.oogasawa.slmime;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the token ids that the model reads for one conversion:
 * {@code reading=word ... SEP <text before the cursor> SEP <reading> EOS}, without the first part when there are no
 * hints. The text before the cursor is cut to its last characters and may be empty.
 */
public final class SourceIds {

    /** Token id of {@code [SEP]}, fixed by the tokenizer. */
    public static final int SEP_ID = 4;

    /** Token id of {@code [EOS]}. */
    public static final int EOS_ID = 2;

    /** The character that stands for {@code [SEP]} in the training rows. */
    static final int SEP_CHAR = 0x1f;

    private SourceIds() {
    }

    /** The last {@code count} characters (code points) of {@code text}. */
    static String tail(String text, int count) {
        if (text == null || text.isEmpty() || count <= 0) {
            return "";
        }
        int points = text.codePointCount(0, text.length());
        if (points <= count) {
            return text;
        }
        return text.substring(text.offsetByCodePoints(0, points - count));
    }

    /** The source of {@link #withHints} as text, with {@link #SEP_CHAR} for SEP, as the training rows have it. */
    static String text(String context, String reading, int contextChars, List<DictionaryHints.Hint> hints,
                       int maxLen) {
        String sep = Character.toString(SEP_CHAR);
        String before = tail(context, contextChars);
        // Without hints the text before the cursor is cut from the left so that the source fits the positions
        String plain = tail(before, maxLen - reading.codePointCount(0, reading.length()) - 1) + sep + reading;
        if (hints.isEmpty()) {
            return plain;
        }
        StringBuilder head = new StringBuilder();
        for (DictionaryHints.Hint h : hints) {
            head.append(head.length() == 0 ? "" : " ").append(h);
        }
        head.append(sep);
        int headLen = head.codePointCount(0, head.length());
        int room = maxLen - headLen - 1 - reading.codePointCount(0, reading.length());
        if (room < 0) {
            return plain;
        }
        return head + tail(before, room) + sep + reading;
    }

    /**
     * The source as token ids. The text before the cursor is cut from the left so that the source before EOS stays
     * within {@code maxLen} characters; when the hints and the reading alone are too long, the hints are left out.
     *
     * @param tokenizer the vocabulary of the model
     * @param context the text before the cursor, or null/empty
     * @param reading the typed hiragana
     * @param contextChars how many characters of the end of {@code context} the model was trained to read
     */
    public static List<Integer> withHints(CharTokenizer tokenizer, String context, String reading, int contextChars,
                                          List<DictionaryHints.Hint> hints, int maxLen) {
        String text = text(context, reading, contextChars, hints, maxLen);
        List<Integer> ids = new ArrayList<>();
        for (int p : text.codePoints().toArray()) {
            ids.addAll(p == SEP_CHAR ? List.of(SEP_ID) : tokenizer.encodeChars(Character.toString(p)));
        }
        ids.add(EOS_ID);
        return ids;
    }
}
