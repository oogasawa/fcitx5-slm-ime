package com.github.oogasawa.slmime;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Whether a conversion says what the user typed: every kana of it stands where the reading has it, and no character
 * of the reading is left out or written twice.
 *
 * <p>The model is not bound to the reading. It sometimes writes 以上ううったら for いじょううったら (う twice), or
 * leaves a part of a long reading out. Kana are checked one by one. A run of kanji may take any plausible part of
 * the reading, since a kanji has many readings and the check has no dictionary of them, except where the words of
 * the text and their readings are known ({@code words}, Sudachi): a word cut short whose missing kana come right
 * after it (以上 read いじょ before ううったら), or a word that takes a kana next to its reading (計画 read んけいかく
 * after ハリマ), is a fault. A word read otherwise (日本 for にっぽん, 面倒 for めんど) is not.</p>
 *
 * <p>Text holding characters that are neither kana nor kanji and were not typed (○ for まる, AI for えーあい) is not
 * judged: it is not a reading written out.</p>
 */
public final class ReadingCheck {

    /** A check that passes everything. */
    public static final ReadingCheck NONE = new ReadingCheck(null, false);

    /** What one fault costs; any alignment costing this much has a fault. */
    private static final double FAULT = 1000;
    private static final double INFINITY = Double.MAX_VALUE / 4;
    private static final int LONGEST_PER_KANJI = 5;
    private static final double PREFERRED_PER_KANJI = 2.2;
    private static final double SPREAD_COST = 0.3;
    private static final double OTHER_READING_COST = 1;

    /** A word of the text: as written, and its reading in hiragana (empty when not known). */
    public record Word(String surface, String reading) {
    }

    private final Function<String, List<Word>> words;
    /** False for {@link #NONE}. */
    private final boolean on;

    /**
     * @param words the words of a text with their readings, or {@code null} to check the kana only (a kana written
     *              twice next to a run of kanji then goes unnoticed)
     */
    public ReadingCheck(Function<String, List<Word>> words) {
        this(words, true);
    }

    private ReadingCheck(Function<String, List<Word>> words, boolean on) {
        this.words = words;
        this.on = on;
    }

    /**
     * @param reading what the user typed
     * @param text a conversion of it, with or without {@code |} between bunsetsu
     * @return false when the text leaves out, adds or changes a character of the reading
     */
    public boolean follows(String reading, String text) {
        if (!on || reading == null || text == null) {
            return true;
        }
        String plain = text.replace("|", "");
        if (plain.isEmpty() || !judged(reading, plain)) {
            return true;
        }
        return cost(reading, tokens(plain)) < FAULT;
    }

    private static boolean judged(String reading, String text) {
        String typed = nfkc(reading);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (!isKana(c) && !ReadingAligner.isKanji(c) && !typed.contains(nfkc(String.valueOf(c)))) {
                return false;
            }
        }
        return true;
    }

    private enum Kind { KANA, KANJI, OTHER }

    /** A kana, another character, or a run of kanji with its reading (empty when not known). */
    private record Token(Kind kind, String text, String reading) {
    }

    private List<Token> tokens(String text) {
        List<Word> ws = null;
        if (words != null) {
            try {
                ws = words.apply(text);
            } catch (RuntimeException e) {
                ws = null;
            }
        }
        if (ws == null || !String.join("", ws.stream().map(Word::surface).toList()).equals(text)) {
            ws = List.of(new Word(text, ""));
        }
        List<Token> tokens = new ArrayList<>();
        for (Word w : ws) {
            addTokens(tokens, w.surface(), w.reading() == null ? "" : hiragana(w.reading()));
        }
        return tokens;
    }

    /**
     * The tokens of one word. The kana it shares with its reading at both ends (起こっ, おこっ) are taken off, so
     * that a word whose middle is one run of kanji gives that run the rest of the reading (起: お).
     */
    private static void addTokens(List<Token> tokens, String s, String r) {
        int a = 0;
        int b = s.length();
        int ra = 0;
        int rb = r.length();
        while (a < b && ra < rb && isKana(s.charAt(a)) && hiragana(s.charAt(a)) == r.charAt(ra)) {
            a++;
            ra++;
        }
        while (b > a && rb > ra && isKana(s.charAt(b - 1)) && hiragana(s.charAt(b - 1)) == r.charAt(rb - 1)) {
            b--;
            rb--;
        }
        boolean oneRun = a < b && !r.isEmpty();
        for (int k = a; k < b && oneRun; k++) {
            oneRun = ReadingAligner.isKanji(s.charAt(k));
        }
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (oneRun && i == a) {
                tokens.add(new Token(Kind.KANJI, s.substring(a, b), r.substring(ra, rb)));
                i = b;
            } else if (ReadingAligner.isKanji(c)) {
                int j = i;
                while (j < s.length() && ReadingAligner.isKanji(s.charAt(j))) {
                    j++;
                }
                tokens.add(new Token(Kind.KANJI, s.substring(i, j), ""));
                i = j;
            } else {
                tokens.add(new Token(isKana(c) ? Kind.KANA : Kind.OTHER, String.valueOf(c), ""));
                i++;
            }
        }
    }

    /** The kana written right after token {@code from - 1}, in hiragana. */
    private static String kanaFrom(List<Token> tokens, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < tokens.size() && tokens.get(i).kind == Kind.KANA; i++) {
            b.append(hiragana(tokens.get(i).text.charAt(0)));
        }
        return b.toString();
    }

    /** The cheapest alignment of the tokens with the whole reading; {@link #FAULT} or more when it has a fault. */
    private static double cost(String reading, List<Token> tokens) {
        int m = reading.length();
        int n = tokens.size();
        double[][] cost = new double[n + 1][m + 1];
        for (double[] row : cost) {
            Arrays.fill(row, INFINITY);
        }
        cost[0][0] = 0;
        for (int t = 0; t < n; t++) {
            Token token = tokens.get(t);
            for (int i = 0; i <= m; i++) {
                double here = cost[t][i];
                if (here >= INFINITY) {
                    continue;
                }
                if (token.kind == Kind.KANJI) {
                    int length = token.text.length();
                    int longest = Math.min(m - i, LONGEST_PER_KANJI * length);
                    for (int k = length; k <= longest; k++) {
                        double step = kanjiCost(token, reading.substring(i, i + k), tokens, t);
                        if (here + step < cost[t + 1][i + k]) {
                            cost[t + 1][i + k] = here + step;
                        }
                    }
                } else if (i < m) {
                    char typed = reading.charAt(i);
                    char written = token.text.charAt(0);
                    boolean same = token.kind == Kind.KANA
                            ? hiragana(written) == hiragana(typed)
                            : nfkc(String.valueOf(written)).equals(nfkc(String.valueOf(typed)));
                    double step = same ? 0 : FAULT;
                    if (here + step < cost[t + 1][i + 1]) {
                        cost[t + 1][i + 1] = here + step;
                    }
                }
            }
        }
        return cost[n][m] >= INFINITY ? Double.POSITIVE_INFINITY : cost[n][m];
    }

    private static double kanjiCost(Token token, String span, List<Token> tokens, int t) {
        String r = token.reading;
        if (r.isEmpty()) {
            return SPREAD_COST * Math.abs(span.length() - PREFERRED_PER_KANJI * token.text.length());
        }
        if (span.equals(r)) {
            return 0;
        }
        // cut short, and what it lacks is written after it: the kana are there twice
        if (r.startsWith(span) && kanaFrom(tokens, t + 1).startsWith(r.substring(span.length()))) {
            return FAULT;
        }
        // its reading and a typed kana more, which the text does not write
        if (span.length() > r.length() && (span.startsWith(r) || span.endsWith(r))) {
            return FAULT;
        }
        return OTHER_READING_COST;
    }

    static boolean isKana(char c) {
        return (c >= 'ぁ' && c <= 'ゖ') || (c >= 'ァ' && c <= 'ヺ') || c == 'ー' || c == 'ゝ' || c == 'ゞ'
                || c == 'ヽ' || c == 'ヾ';
    }

    private static char hiragana(char c) {
        return c >= 'ァ' && c <= 'ヶ' ? (char) (c - 0x60) : c;
    }

    private static String hiragana(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            b.append(hiragana(s.charAt(i)));
        }
        return b.toString();
    }

    private static String nfkc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC);
    }
}
