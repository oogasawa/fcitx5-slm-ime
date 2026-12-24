package com.github.oogasawa.slmime.dataprocessing.prod;

import java.text.Normalizer;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The loose scoring "P3" of the benchmark: it counts the places to correct in a sentence like
 * {@link ReadingBands#places(String, String)} (the strict scoring "P0"), but a place whose difference is only one of
 * notation is not counted. It is a port of {@code score_variants.py} (pattern P3) of the FineWeb-2 comparison.
 *
 * <p>The steps are: (1) both texts are folded: NFKC normalisation (full and half width), then 『 and 』 become 「 and 」,
 * the comma variants become 、, the full stop variants become 。, and 〜 and ～ become ~; (2) the opcodes of {@code
 * PySequenceMatcher.ofStrings(reference, output, false)} other than {@code equal} are the places; (3) a place is not
 * counted when its difference is of one of these kinds: width (full or half) of a character, two different runs of
 * kanji numerals and digits that contain a kanji numeral (a kanji numeral against a digit, but also two different
 * numbers such as 三 and 四), hiragana against katakana, the long vowel mark present or absent, the long vowel mark
 * against a vowel kana, punctuation, brackets and symbols, okurigana (a difference of hiragana only, right after a
 * kanji), or a kana spelling against a kanji spelling. Any other place (different kanji, other characters) is counted.
 *
 * <p>Limitation: okurigana and a particle cannot be told apart by the characters alone. A place of hiragana only
 * right after a kanji is therefore forgiven as an okurigana difference even when it is a wrong particle: for the
 * reference 本を and the output 本は the score is 0 places to correct.
 */
public final class LooseScoring {
    /** Matches a non-empty text that is all hiragana (U+3041 to U+3096). */
    private static final Pattern HIRAGANA = Pattern.compile("^[ぁ-ゖ]+$");
    /** Matches one kanji: the CJK unified ideographs U+4E00 to U+9FFF and the signs 々 and 〆. */
    private static final Pattern KANJI = Pattern.compile("[一-鿿々〆]");
    /** The long vowel mark and the five vowel kana, removed to compare two spellings of a long vowel. */
    private static final Pattern VOWELS = Pattern.compile("[ーあいうえお]");
    /** The code points of the kanji numerals. */
    private static final Set<Integer> NUMERALS = Set.of((int) '〇', (int) '一', (int) '二', (int) '三', (int) '四',
            (int) '五', (int) '六', (int) '七', (int) '八', (int) '九', (int) '十', (int) '百', (int) '千', (int) '万');

    /** Prevents instantiation; the class only has static members. */
    private LooseScoring() {
    }

    /**
     * Returns whether a code point is a letter or a number of any kind.
     *
     * @param c the code point
     * @return true for letters, decimal digits, letter numbers and other numbers
     */
    private static boolean alnum(int c) {
        if (Character.isLetter(c) || Character.isDigit(c)) {
            return true;
        }
        int t = Character.getType(c);
        return t == Character.LETTER_NUMBER || t == Character.OTHER_NUMBER;
    }

    /**
     * Decides of which kind one place of difference is; the kinds are tried in the order of the code and the first that
     * fits wins.
     *
     * @param r the code points of the folded reference
     * @param o the code points of the folded output
     * @param a the start of the differing part in {@code r}
     * @param b the end (exclusive) of the differing part in {@code r}
     * @param c the start of the differing part in {@code o}
     * @param d the end (exclusive) of the differing part in {@code o}
     * @return the kind
     */
    private static Kind classify(int[] r, int[] o, int a, int b, int c, int d) {
        String x = text(r, a, b);
        String y = text(o, c, d);
        String xy = x + y;
        if (Normalizer.normalize(x, Normalizer.Form.NFKC).equals(Normalizer.normalize(y, Normalizer.Form.NFKC))) {
            return Kind.WIDTH;
        }
        boolean allNumeric = !x.isEmpty() && !y.isEmpty()
                && xy.codePoints().allMatch(ch -> NUMERALS.contains(ch) || Character.isDigit(ch));
        boolean hasNumeral = x.codePoints().anyMatch(NUMERALS::contains) || y.codePoints().anyMatch(NUMERALS::contains);
        if (allNumeric && hasNumeral) {
            return Kind.NUMERAL;
        }
        if (toKatakana(x).equals(toKatakana(y)) && !x.equals(y)) {
            return Kind.HIRA_KATA;
        }
        if (x.replace("ー", "").equals(y.replace("ー", "")) && !x.equals(y)) {
            return Kind.LONG_MARK;
        }
        if (VOWELS.matcher(x).replaceAll("").equals(VOWELS.matcher(y).replaceAll("")) && xy.contains("ー")) {
            return Kind.LONG_VOWEL;
        }
        if (!xy.isEmpty() && xy.codePoints().allMatch(ch -> !alnum(ch) && !('ぁ' <= ch && ch <= 'ヺ')
                && !KANJI.matcher(new String(Character.toChars(ch))).find())) {
            return Kind.SYMBOL;
        }
        boolean afterKanji = a > 0 && KANJI.matcher(new String(Character.toChars(r[a - 1]))).lookingAt();
        if ((x.isEmpty() || isHiragana(x)) && (y.isEmpty() || isHiragana(y)) && afterKanji) {
            return Kind.OKURIGANA;
        }
        if ((isHiragana(x) && KANJI.matcher(y).find()) || (isHiragana(y) && KANJI.matcher(x).find())) {
            return Kind.KANA_KANJI;
        }
        if (KANJI.matcher(x).find() && KANJI.matcher(y).find()) {
            return Kind.KANJI;
        }
        return Kind.OTHER;
    }

    /**
     * Folds a text (the {@code fold} function of {@code compare_systems.py}) so that differences of width, quotation
     * marks, commas, full stops and wave dashes disappear.
     *
     * @param text the text
     * @return the text after NFKC and the replacement of these marks
     */
    public static String fold(String text) {
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(n.length());
        n.codePoints().forEach(c -> sb.appendCodePoint(switch (c) {
            case '『' -> '「';
            case '』' -> '」';
            case '，', ',' -> '、';
            case '．', '.' -> '。';
            case '〜', '～' -> '~';
            default -> c;
        }));
        return sb.toString();
    }

    /**
     * Returns whether a text is non-empty and all hiragana.
     *
     * @param s the text
     * @return true when every character is hiragana
     */
    private static boolean isHiragana(String s) {
        return HIRAGANA.matcher(s).find();
    }

    /**
     * Counts the places to correct under the loose scoring.
     *
     * @param reference the correct text without the bunsetsu marks
     * @param output    the converted text without the bunsetsu marks
     * @return the number of places that remain after the folding and the tolerated kinds
     */
    public static int places(String reference, String output) {
        String ref = fold(reference);
        String out = fold(output);
        int[] r = ref.codePoints().toArray();
        int[] o = out.codePoints().toArray();
        int n = 0;
        for (PySequenceMatcher.Opcode op : PySequenceMatcher.ofStrings(ref, out, false).getOpcodes()) {
            if (op.tag().equals("equal")) {
                continue;
            }
            Kind kind = classify(r, o, op.i1(), op.i2(), op.j1(), op.j2());
            switch (kind) {
                case WIDTH, NUMERAL, HIRA_KATA, LONG_MARK, LONG_VOWEL, SYMBOL, OKURIGANA, KANA_KANJI -> { }
                default -> n++;
            }
        }
        return n;
    }

    /**
     * Returns a part of a code point array as a string.
     *
     * @param cps  the code points
     * @param from the start index
     * @param to   the end index, exclusive
     * @return the string
     */
    private static String text(int[] cps, int from, int to) {
        return new String(cps, from, to - from);
    }

    /**
     * Replaces every hiragana (U+3041 to U+3096) with the katakana 96 code points above it.
     *
     * @param s the text
     * @return the text with katakana
     */
    private static String toKatakana(String s) {
        StringBuilder sb = new StringBuilder();
        s.codePoints().forEach(c -> sb.appendCodePoint('ぁ' <= c && c <= 'ゖ' ? c + 96 : c));
        return sb.toString();
    }

    /**
     * The kinds of a place of difference. All are tolerated except {@link #KANJI} and {@link #OTHER}, which are
     * counted.
     */
    private enum Kind {
        /** Only the width (full or half) differs. */
        WIDTH, /**
         * Numbers that differ and contain a kanji numeral, such as a kanji numeral against a digit.
         */ NUMERAL, /**
         * Hiragana against katakana.
         */ HIRA_KATA, /**
         * The long vowel mark is present on one side only.
         */ LONG_MARK, /**
         * The long vowel mark against a vowel kana.
         */ LONG_VOWEL, /**
         * Punctuation, brackets and symbols only.
         */ SYMBOL, /**
         * Hiragana only, right after a kanji.
         */ OKURIGANA, /**
         * A kana spelling against a kanji spelling.
         */ KANA_KANJI, /**
         * Different kanji; counted.
         */ KANJI, /**
         * Any other difference; counted.
         */ OTHER
    }
}
