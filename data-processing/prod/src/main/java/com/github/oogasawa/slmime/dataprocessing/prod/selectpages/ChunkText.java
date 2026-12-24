package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.github.oogasawa.slmime.dataprocessing.prod.PyRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The sentence handling of {@code fineweb/make_chunks.py}: splitting a document into sentences, judging a sentence
 * and picking one run of neighbouring good sentences.
 *
 * <p>The patterns are compiled with {@code UNIX_LINES}, so that {@code .} excludes only {@code \n} and {@code $} means
 * the end of the text or before a final {@code \n}, as in Python's {@code re}. Every character class here is a literal
 * set, and Java and Python both match whole code points.
 */
public final class ChunkText {
    /** Matches one sentence: text up to and including its closing marks, or a final piece with no ending mark. */
    private static final Pattern SENTENCE = Pattern.compile(
            "[^。！？]*[。！？]+[」』）)]*|[^。！？]+$",
            Pattern.UNIX_LINES);
    /** Matches markers of URLs, e-mail addresses, copyright signs and HTML entities. */
    private static final Pattern URLISH = Pattern.compile(
            "https?:|www\\.|@|\\.com|\\.jp/|©|&#|&[a-z]+;", Pattern.UNIX_LINES);
    /** Matches a character repeated five or more times in a row. */
    private static final Pattern REPEAT = Pattern.compile("(.)\\1{4,}", Pattern.UNIX_LINES);
    /** Words of spam, adult, gambling and web-navigation text; a sentence containing one is rejected. */
    private static final String[] BLOCKED = {"出会い系", "カジノ", "アダルト", "エロ", "風俗", "無修正", "セフレ", "パチンコ",
        "消費者金融", "キャッシング", "オンラインカジノ", "副業で", "稼げる", "ログイン", "会員登録", "お問い合わせ", "クリックして", "この記事は"};
    /** The characters that a usable sentence may end with: sentence-final marks and closing brackets. */
    private static final String ENDINGS = "。！？」』）)";

    /** Not instantiable: static helpers only. */
    private ChunkText() {
    }

    /**
     * Judges one sentence: it is usable if it has 8 to 100 characters, no {@code |} or tab, no URL-like marker, an
     * ending character, no character outside the BMP and no run of five equal characters, at least 20 % hiragana,
     * at most 20 % ASCII letters and digits, at least 70 % kana and kanji, and no blocked word. The tests are applied
     * in this order and the first that fails gives the reason. The limits 8, 100, 20 % and 70 % are chosen by hand;
     * no measurement is recorded.
     *
     * @param s the sentence, not empty
     * @return null if the sentence is usable; otherwise the reason: {@code length}, {@code separator}, {@code url},
     *         {@code no-ending}, {@code outside-bmp}, {@code repeat}, {@code few-hiragana}, {@code ascii},
     *         {@code not-japanese} or {@code blocked}
     */
    public static String goodSentence(String s) {
        int n = PyText.len(s);
        if (n < 8 || n > 100) {
            return "length";
        }
        if (s.indexOf('|') >= 0 || s.indexOf('\t') >= 0) {
            return "separator";
        }
        if (URLISH.matcher(s).find()) {
            return "url";
        }
        if (ENDINGS.indexOf(s.codePointBefore(s.length())) < 0) {
            return "no-ending";
        }
        if (s.codePoints().anyMatch(c -> c > 0xFFFF)) {
            return "outside-bmp";
        }
        if (REPEAT.matcher(s).find()) {
            return "repeat";
        }
        int[] k = kindCounts(s);
        int hira = k[0];
        if (hira < 0.2 * n) {
            return "few-hiragana";
        }
        if (k[3] > 0.2 * n) {
            return "ascii";
        }
        if ((hira + k[1] + k[2]) < 0.7 * n) {
            return "not-japanese";
        }
        for (String w : BLOCKED) {
            if (s.contains(w)) {
                return "blocked";
            }
        }
        return null;
    }

    /**
     * Counts the characters of each kind, as {@code kind_counts} of the Python program does. Hiragana is U+3041 to
     * U+309F, katakana U+30A0 to U+30FF, kanji U+4E00 to U+9FFF, U+3400 to U+4DBF, 々 and 〆; other characters are
     * not counted.
     *
     * @param s the text
     * @return an array {@code {hiragana, katakana, kanji, ascii letters and digits}} of counts of code points
     */
    static int[] kindCounts(String s) {
        int hira = 0;
        int kata = 0;
        int kanji = 0;
        int asciiAlnum = 0;
        for (int i = 0; i < s.length(); ) {
            int o = s.codePointAt(i);
            i += Character.charCount(o);
            if (o >= 0x3041 && o <= 0x309F) {
                hira++;
            } else if (o >= 0x30A0 && o <= 0x30FF) {
                kata++;
            } else if ((o >= 0x4E00 && o <= 0x9FFF) || (o >= 0x3400 && o <= 0x4DBF) || o == 0x3005 || o == 0x3006) {
                kanji++;
            } else if (o < 0x80 && ((o >= '0' && o <= '9') || (o >= 'A' && o <= 'Z') || (o >= 'a' && o <= 'z'))) {
                asciiAlnum++;
            }
        }
        return new int[] {hira, kata, kanji, asciiAlnum};
    }

    /**
     * Picks one run of neighbouring usable sentences (at least 3) from the document, or null if there is none. A run
     * longer than {@code runLength} is cut to a random window of that length.
     *
     * @param sentences the sentences of the document in order
     * @param rng       the random source, shared with the caller so that the sequence is reproducible
     * @param runLength the maximum number of sentences of the run
     * @param reasons   counts of the rejection reasons; updated for every rejected sentence
     * @return the chosen run, 3 sentences or more; null if no run has 3 neighbouring usable sentences. The minimum of 3
     *         is chosen by hand; no measurement is recorded.
     */
    public static List<String> pickRun(List<String> sentences, PyRandom rng, int runLength,
            Map<String, Integer> reasons) {
        List<List<String>> runs = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (String s : sentences) {
            String why = goodSentence(s);
            if (why == null) {
                current.add(s);
            } else {
                reasons.merge(why, 1, Integer::sum);
                if (current.size() >= 3) {
                    runs.add(current);
                }
                current = new ArrayList<>();
            }
        }
        if (current.size() >= 3) {
            runs.add(current);
        }
        if (runs.isEmpty()) {
            return null;
        }
        List<String> run = rng.choice(runs);
        if (run.size() > runLength) {
            int start = (int) rng.randrange(0, run.size() - runLength + 1);
            run = run.subList(start, start + runLength);
        }
        return run;
    }

    /**
     * Cuts a document into sentences; a paragraph break ends a sentence.
     *
     * @param text the document
     * @return the sentences in order, trimmed, none empty; empty for a text with no sentence
     */
    public static List<String> sentencesOf(String text) {
        List<String> out = new ArrayList<>();
        for (String para : PyText.split(text, "\n")) {
            para = PyText.strip(para);
            if (para.isEmpty()) {
                continue;
            }
            Matcher m = SENTENCE.matcher(para);
            while (m.find()) {
                String s = PyText.strip(m.group());
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }
}
