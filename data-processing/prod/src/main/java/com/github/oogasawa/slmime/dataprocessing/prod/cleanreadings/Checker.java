package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Port of {@code Anthy-dicts/tools/bunsetsu_check.py} and of the parts of {@code reading_check.py} it uses:
 * whether the reading of a bunsetsu can be made of the readings of its characters (KANJIDIC2) and words (JMdict).
 * Python indexes str by code point; where an index or a length matters, this class works on code points.
 */
public final class Checker {

    /** One reading of a kanji or word and its kind: on, kun, stem, kana or word. */
    public record Reading(String text, String kind) {
    }

    /** The longest word, in code points, that is looked up in the word table. */
    private static final int LONGEST_WORD = 12;

    private static final Map<Character, Character> VOICED = zip("かきくけこさしすせそたちつてとはひふへほ",
            "がぎぐげござじずぜぞだぢづでどばびぶべぼ");
    private static final Map<Character, Character> P_SOUND = zip("はひふへほ", "ぱぴぷぺぽ");
    private static final Map<Character, Character> RENYOU = zip("うくぐすつぬぶむる", "いきぎしちにびみり");
    private static final String AFTER_SOKUON = "かきくけこさしすせそたちつてとぱぴぷぺぽ";
    private static final Map<Character, String> LIAISON = Map.of('あ', "な", 'い', "に", 'う', "ぬ", 'え', "ね",
            'お', "の", 'や', "にゃ", 'ゆ', "にゅ", 'よ', "にょ");

    private static final Pattern LITERAL = Pattern.compile("(?s)<literal>(.)</literal>");
    private static final Pattern READING_OR_NANORI = Pattern.compile(
            "<reading r_type=\"ja_(on|kun)\">([^<]+)</reading>|<nanori>([^<]+)</nanori>");
    private static final Pattern KUN = Pattern.compile("<reading r_type=\"ja_kun\">([^<]+)</reading>");

    private Checker() {
    }

    private static Map<Character, Character> zip(String keys, String values) {
        Map<Character, Character> map = new HashMap<>();
        for (int i = 0; i < keys.length(); i++) {
            map.put(keys.charAt(i), values.charAt(i));
        }
        return map;
    }

    /**
     * reading_check.hiragana: katakana ァ..ヶ to hiragana, other characters as they are.
     *
     * @param text the text
     * @return the text with its katakana converted
     */
    public static String hiragana(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(c >= 'ァ' && c <= 'ヶ' ? (char) (c - 0x60) : c);
        }
        return sb.toString();
    }

    /**
     * bunsetsu_check.is_kanji: whether a code point is a CJK ideograph, the iteration mark 々 or an extension
     * ideograph.
     *
     * @param c the code point
     * @return true if it counts as a kanji
     */
    public static boolean isKanji(int c) {
        return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF) || c == 0x3005
                || (c >= 0x20000 && c <= 0x3134F);
    }

    /**
     * clean_readings.has_kanji: whether a text has at least one kanji code point.
     *
     * @param text the text
     * @return true if it has a kanji
     */
    public static boolean hasKanji(String text) {
        return text.codePoints().anyMatch(c -> (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF)
                || c == 0x3005 || c >= 0x20000);
    }

    /** Python {@code str.strip("-")}. */
    private static String stripHyphen(String s) {
        int from = 0;
        int to = s.length();
        while (from < to && s.charAt(from) == '-') {
            from++;
        }
        while (to > from && s.charAt(to - 1) == '-') {
            to--;
        }
        return s.substring(from, to);
    }

    /** Drops the last code point (Python s[:-1]). */
    private static String dropLast(String s) {
        return s.substring(0, s.offsetByCodePoints(s.length(), -1));
    }

    private static int lastCodePoint(String s) {
        return s.codePointBefore(s.length());
    }

    private static BufferedReader openGzip(Path path) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        return new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(path)), decoder));
    }

    /** reading_check.load: kanji -> set of (reading, kind), kind on or kun (the name readings count as kun). */
    private static Map<Integer, Set<Reading>> loadKanjidic(Path path) throws IOException {
        Map<Integer, Set<Reading>> readings = new HashMap<>();
        Integer literal = null;
        try (BufferedReader in = openGzip(path)) {
            String line;
            while ((line = in.readLine()) != null) {
                Matcher m = LITERAL.matcher(line);
                if (m.find()) {
                    literal = m.group(1).codePointAt(0);
                    readings.put(literal, new HashSet<>());
                    continue;
                }
                m = READING_OR_NANORI.matcher(line);
                if (!m.find() || literal == null) {
                    continue;
                }
                Set<Reading> set = readings.get(literal);
                if (m.group(3) != null) {
                    set.add(new Reading(m.group(3), "kun"));
                } else if (m.group(1).equals("on")) {
                    set.add(new Reading(hiragana(m.group(2)), "on"));
                } else {
                    String text = stripHyphen(m.group(2));
                    int dot = text.indexOf('.');
                    String stem = dot < 0 ? text : text.substring(0, dot);
                    String okurigana = dot < 0 ? "" : text.substring(dot + 1);
                    if (okurigana.isEmpty()) {
                        set.add(new Reading(stem, "kun"));
                    } else {
                        set.add(new Reading(stem + okurigana, "kun"));
                        if (okurigana.endsWith("る") && okurigana.codePointCount(0, okurigana.length()) > 1) {
                            set.add(new Reading(stem + dropLast(okurigana), "kun"));
                        }
                        int last = lastCodePoint(okurigana);
                        if (last < 0x10000 && RENYOU.containsKey((char) last)) {
                            set.add(new Reading(stem + dropLast(okurigana) + RENYOU.get((char) last), "kun"));
                        }
                    }
                }
            }
        }
        return readings;
    }

    /**
     * bunsetsu_check.load_readings: the readings of KANJIDIC2, with the kun readings that have okurigana also
     * added as their stem alone (kind {@code stem}).
     *
     * @param kanjidic the gzipped KANJIDIC2 XML file
     * @return the readings of each kanji code point
     * @throws IOException if the file cannot be read or is not valid UTF-8
     */
    public static Map<Integer, Set<Reading>> loadReadings(Path kanjidic) throws IOException {
        Map<Integer, Set<Reading>> readings = loadKanjidic(kanjidic);
        Integer literal = null;
        try (BufferedReader in = openGzip(kanjidic)) {
            String line;
            while ((line = in.readLine()) != null) {
                Matcher m = LITERAL.matcher(line);
                if (m.find()) {
                    literal = m.group(1).codePointAt(0);
                    continue;
                }
                m = KUN.matcher(line);
                if (m.find() && literal != null) {
                    String text = stripHyphen(m.group(1));
                    int dot = text.indexOf('.');
                    if (dot >= 0) {
                        String stem = text.substring(0, dot);
                        String okurigana = text.substring(dot + 1);
                        if (!okurigana.isEmpty() && !stem.isEmpty()) {
                            readings.get(literal).add(new Reading(stem, "stem"));
                        }
                    }
                }
            }
        }
        return readings;
    }

    /**
     * bunsetsu_check.load_words: word -> set of readings, for the words that have a kanji and 2 to 12 characters.
     *
     * @param path the tab-separated file of reading and word, or null for no words
     * @return the readings of each word (empty if {@code path} is null)
     * @throws IOException if the file cannot be read or is not valid UTF-8
     */
    public static Map<String, Set<String>> loadWords(Path path) throws IOException {
        Map<String, Set<String>> words = new HashMap<>();
        if (path == null) {
            return words;
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        try (BufferedReader in = new BufferedReader(new InputStreamReader(Files.newInputStream(path), decoder))) {
            String line;
            while ((line = in.readLine()) != null) {
                String[] columns = line.split("\t", -1);
                if (columns.length < 2) {
                    continue;
                }
                String reading = hiragana(columns[0]);
                String word = columns[1];
                int length = word.codePointCount(0, word.length());
                if (length > 1 && length <= LONGEST_WORD && word.codePoints().anyMatch(Checker::isKanji)) {
                    words.computeIfAbsent(word, k -> new HashSet<>()).add(reading);
                }
            }
        }
        return words;
    }

    /**
     * The forms a reading of one character (or of one word) may take at its place in the bunsetsu.
     *
     * @param reading the reading
     * @param kind    on, kun, stem, kana or word
     * @param first   true if it is at the start of the bunsetsu
     * @param last    true if it is at the end of the bunsetsu
     * @param before  the reading text already matched before it
     * @return the possible forms, the reading itself first
     */
    static Set<String> forms(String reading, String kind, boolean first, boolean last, String before) {
        Set<String> found = new LinkedHashSet<>();
        found.add(reading);
        if (!first && !reading.isEmpty()) {
            char r0 = reading.charAt(0);
            boolean kunLike = kind.equals("kun") || kind.equals("stem") || kind.equals("word");
            if (kunLike && VOICED.containsKey(r0)) {
                found.add(VOICED.get(r0) + reading.substring(1));
            }
            if (kind.equals("on")) {
                if (VOICED.containsKey(r0)) {
                    found.add(VOICED.get(r0) + reading.substring(1));
                }
                if ((before.endsWith("ん") || before.endsWith("っ")) && P_SOUND.containsKey(r0)) {
                    found.add(P_SOUND.get(r0) + reading.substring(1));
                }
            }
            if ((kind.equals("on") || kind.equals("kun") || kind.equals("word")) && before.endsWith("ん")
                    && LIAISON.containsKey(r0)) {
                for (String f : new ArrayList<>(found)) {
                    if (!f.isEmpty() && f.charAt(0) == r0) {
                        found.add(LIAISON.get(r0) + f.substring(1));
                    }
                }
            }
        }
        if (!last && !kind.equals("kana")) {
            for (String f : new ArrayList<>(found)) {
                if (f.length() > 1 && "つくちき".indexOf(f.charAt(f.length() - 1)) >= 0) {
                    found.add(f.substring(0, f.length() - 1) + "っ");
                }
            }
        }
        return found;
    }

    /** The readings a code point of the text may take; the iteration mark 々 repeats the code point before it. */
    private static Set<Reading> charOptions(int[] text, int i, Map<Integer, Set<Reading>> readings) {
        int c = text[i];
        if (c == 0x3005 && i > 0) {
            return charOptions(text, i - 1, readings);
        }
        if (c == 'ヶ' || c == 'ケ') {
            return Set.of(new Reading("が", "kun"), new Reading("か", "kun"), new Reading("こ", "kun"),
                    new Reading("け", "kana"));
        }
        if ((c >= 0x3041 && c <= 0x3096) || (c >= 0x30A1 && c <= 0x30FA) || c == 0x30FC) {
            return Set.of(new Reading(hiragana(new String(Character.toChars(c))), "kana"));
        }
        Set<Reading> found = readings.get(c);
        if (found != null) {
            return found;
        }
        return Set.of(new Reading(new String(Character.toChars(c)), "kana"));
    }

    /** A search state: the text index, the position in the reading, the last form matched and its kind. */
    private record State(int i, int position, String before, String lastKind) {
    }

    /**
     * Whether the reading is made of a reading of every character (or word) of the bunsetsu text.
     *
     * @param textString    the kanji text of the bunsetsu
     * @param readingString the reading of the bunsetsu
     * @param readings      the readings of the kanji
     * @param words         the readings of the words
     * @return true if the reading can be made from the text
     */
    public static boolean readable(String textString, String readingString, Map<Integer, Set<Reading>> readings,
            Map<String, Set<String>> words) {
        String reading = hiragana(readingString);
        int[] text = textString.codePoints().toArray();

        Set<State> states = new HashSet<>();
        states.add(new State(0, 0, "", ""));
        Set<State> done = new HashSet<>();
        while (!states.isEmpty()) {
            Set<State> following = new HashSet<>();
            for (State s : states) {
                int i = s.i();
                if (i == text.length) {
                    if (s.position() == reading.length()) {
                        return true;
                    }
                    continue;
                }
                List<Reading> steps = new ArrayList<>();
                List<Integer> lengths = new ArrayList<>();
                for (Reading r : charOptions(text, i, readings)) {
                    steps.add(r);
                    lengths.add(1);
                }
                int max = Math.min(LONGEST_WORD, text.length - i);
                for (int length = 2; length <= max; length++) {
                    Set<String> wordReadings = words.get(new String(text, i, length));
                    if (wordReadings != null) {
                        for (String w : wordReadings) {
                            steps.add(new Reading(w, "word"));
                            lengths.add(length);
                        }
                    }
                }
                for (int k = 0; k < steps.size(); k++) {
                    int end = i + lengths.get(k);
                    Reading step = steps.get(k);
                    for (String form : forms(step.text(), step.kind(), i == 0, end == text.length, s.before())) {
                        if (s.before().endsWith("っ") && !s.lastKind().equals("kana")
                                && (form.isEmpty() || AFTER_SOKUON.indexOf(form.charAt(0)) < 0)) {
                            continue;
                        }
                        if (!form.isEmpty() && reading.startsWith(form, s.position())) {
                            State next = new State(end, s.position() + form.length(), form, step.kind());
                            if (done.add(next)) {
                                following.add(next);
                            }
                        }
                    }
                }
            }
            states = following;
        }
        return false;
    }
}
