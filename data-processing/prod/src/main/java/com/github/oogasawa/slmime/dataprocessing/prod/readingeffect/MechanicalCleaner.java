package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Checker;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The mechanical process, which needs no dictionary, only the text of a bunsetsu and its reading: white space is
 * removed, katakana become hiragana, the punctuation at the start and the end becomes that of the text, and digits and
 * Latin letters that the reading spells out are written again as in the text.
 */
final class MechanicalCleaner {

    private static final String SENTENCE_PUNCTUATION = "、。，．,.！？!?・…‥：；:;";

    private MechanicalCleaner() {
    }

    /** The cleaned reading of one bunsetsu; an empty reading stays empty. */
    static String clean(String text, String reading) {
        String plain = plain(reading);
        if (plain.isEmpty()) {
            return plain;
        }
        return restore(text, punctuation(text, plain));
    }

    /** The reading without white space, with katakana turned into hiragana. */
    static String plain(String reading) {
        StringBuilder sb = new StringBuilder(reading.length());
        reading.codePoints().filter(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c))
                .forEach(sb::appendCodePoint);
        return Checker.hiragana(sb.toString());
    }

    /** Punctuation that is never read aloud: brackets, quotes and the punctuation of a sentence. */
    private static boolean isMark(char c) {
        int type = Character.getType(c);
        return type == Character.START_PUNCTUATION || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION
                || c == '"' || c == '\'' || SENTENCE_PUNCTUATION.indexOf(c) >= 0;
    }

    private static int leading(String s) {
        int i = 0;
        // a period before a letter or digit is part of a name such as .NET
        while (i < s.length() && isMark(s.charAt(i)) && s.charAt(i) != '.' && s.charAt(i) != '．') {
            i++;
        }
        return i;
    }

    private static int trailing(String s, int from) {
        int i = s.length();
        while (i > from && isMark(s.charAt(i - 1))) {
            i--;
        }
        return i;
    }

    private static String punctuation(String text, String reading) {
        String source = plain(text);
        int from = leading(source);
        int to = trailing(source, from);
        int a = leading(reading);
        int b = trailing(reading, a);
        if (from == to) {
            return source;
        }
        return source.substring(0, from) + reading.substring(a, b) + source.substring(to);
    }

    private enum Kind { RUN_DIGITS, RUN_LETTERS, KANA, MARK, OTHER, KANJI }

    private record Segment(Kind kind, String original, String ascii) {
    }

    private record Best(int score, int end, Best next) {
    }

    /** Writes the digits and letters of the text again where the reading spells them out. */
    private static String restore(String text, String reading) {
        List<Segment> segments = segments(text);
        if (segments.stream().noneMatch(s -> s.kind() == Kind.RUN_DIGITS || s.kind() == Kind.RUN_LETTERS)) {
            return reading;
        }
        Best[][] memo = new Best[segments.size()][reading.length() + 1];
        boolean[][] known = new boolean[segments.size()][reading.length() + 1];
        Best best = align(segments, reading, 0, 0, memo, known);
        if (best == null) {
            return reading;
        }
        StringBuilder sb = new StringBuilder();
        int from = 0;
        int i = 0;
        for (Best b = best; b != null && i < segments.size(); b = b.next(), i++) {
            Segment segment = segments.get(i);
            int to = Math.abs(b.end()) - 1;
            // a positive end marks a run matched by a rule
            sb.append(b.end() > 0 ? segment.original() : reading.substring(from, to));
            from = to;
        }
        return sb.toString();
    }

    /**
     * The best way to cut the rest of the reading into the rest of the segments: as many runs as possible matched by
     * the rules, then the longest matches. End positions are stored plus one, negative when the reading is kept.
     */
    private static Best align(List<Segment> segments, String reading, int i, int pos, Best[][] memo,
            boolean[][] known) {
        if (i == segments.size()) {
            return pos == reading.length() ? new Best(0, -(pos + 1), null) : null;
        }
        if (known[i][pos]) {
            return memo[i][pos];
        }
        Segment segment = segments.get(i);
        int n = reading.length();
        Best best = null;
        switch (segment.kind()) {
            case KANA -> {
                if (pos < n && sameKana(segment.original().charAt(0), reading.charAt(pos))) {
                    best = better(best, segments, reading, i, pos + 1, 0, false, memo, known);
                }
            }
            case MARK -> {
                if (pos < n && reading.startsWith(segment.original(), pos)) {
                    best = better(best, segments, reading, i, pos + segment.original().length(), 0, false, memo,
                            known);
                }
                best = better(best, segments, reading, i, pos, 0, false, memo, known);
            }
            case OTHER -> {
                for (int end = pos; end <= n; end++) {
                    best = better(best, segments, reading, i, end, 0, false, memo, known);
                }
            }
            case KANJI -> {
                for (int end = pos + 1; end <= n; end++) {
                    best = better(best, segments, reading, i, end, 0, false, memo, known);
                }
            }
            case RUN_DIGITS, RUN_LETTERS -> {
                for (int end : ruleEnds(segment, reading, pos)) {
                    best = better(best, segments, reading, i, end, 1000 + end - pos, true, memo, known);
                }
                for (int end = pos + 1; end <= n; end++) {
                    best = better(best, segments, reading, i, end, 0, false, memo, known);
                }
            }
        }
        known[i][pos] = true;
        memo[i][pos] = best;
        return best;
    }

    private static Best better(Best best, List<Segment> segments, String reading, int i, int end, int score,
            boolean matched, Best[][] memo, boolean[][] known) {
        Best rest = align(segments, reading, i + 1, end, memo, known);
        if (rest == null || (best != null && best.score() >= score + rest.score())) {
            return best;
        }
        return new Best(score + rest.score(), matched ? end + 1 : -(end + 1), i + 1 == segments.size() ? null : rest);
    }

    /** Where a reading of the run that the rules make can end, when it starts at {@code pos}. */
    private static Set<Integer> ruleEnds(Segment segment, String reading, int pos) {
        Set<Integer> ends = new HashSet<>();
        // the run left as it is, in either width
        int length = segment.ascii().length();
        if (pos + length <= reading.length() && Normalizer.normalize(reading.substring(pos, pos + length),
                Normalizer.Form.NFKC).equalsIgnoreCase(segment.ascii())) {
            ends.add(pos + length);
        }
        List<List<Set<String>>> readings = segment.kind() == Kind.RUN_DIGITS ? SpellingReadings.number(segment.ascii())
                : List.of(SpellingReadings.letters(segment.ascii()));
        for (List<Set<String>> steps : readings) {
            Set<Integer> at = Set.of(pos);
            for (Set<String> step : steps) {
                Set<Integer> next = new HashSet<>();
                for (int from : at) {
                    for (String alternative : step) {
                        if (reading.startsWith(alternative, from)) {
                            next.add(from + alternative.length());
                        }
                    }
                }
                at = next;
            }
            for (int end : at) {
                // よっか and the like: a small kana after the match shows that the number was read another way
                if (end == reading.length() || "っゃゅょ".indexOf(reading.charAt(end)) < 0) {
                    ends.add(end);
                }
            }
        }
        return ends;
    }

    private static boolean sameKana(char text, char read) {
        char t = Checker.hiragana(String.valueOf(text)).charAt(0);
        return t == read || t == 'ー' || (t == 'は' && read == 'わ') || (t == 'へ' && read == 'え')
                || (t == 'を' && read == 'お');
    }

    private static List<Segment> segments(String text) {
        List<Segment> segments = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            int c = text.codePointAt(i);
            int end = i + Character.charCount(c);
            if (isDigit(c)) {
                while (end < text.length() && (isDigit(text.charAt(end)) || (".,．，".indexOf(text.charAt(end)) >= 0
                        && end + 1 < text.length() && isDigit(text.charAt(end + 1))))) {
                    end++;
                }
                segments.add(run(Kind.RUN_DIGITS, text.substring(i, end)));
            } else if (isLetter(c)) {
                while (end < text.length() && isLetter(text.charAt(end))) {
                    end++;
                }
                segments.add(run(Kind.RUN_LETTERS, text.substring(i, end)));
            } else if ((c >= 0x3041 && c <= 0x3096) || (c >= 0x30A1 && c <= 0x30F4) || c == 0x30FC) {
                segments.add(new Segment(Kind.KANA, text.substring(i, end), ""));
            } else if (Checker.isKanji(c) || c == 'ヶ' || c == '〇') {
                while (end < text.length() && Checker.isKanji(text.codePointAt(end))) {
                    end += Character.charCount(text.codePointAt(end));
                }
                segments.add(new Segment(Kind.KANJI, text.substring(i, end), ""));
            } else if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                String s = text.substring(i, end);
                segments.add(new Segment(end - i == 1 && isMark(s.charAt(0)) ? Kind.MARK : Kind.OTHER, s, ""));
            }
            i = end;
        }
        return segments;
    }

    private static Segment run(Kind kind, String original) {
        return new Segment(kind, original, Normalizer.normalize(original, Normalizer.Form.NFKC));
    }

    private static boolean isDigit(int c) {
        return (c >= '0' && c <= '9') || (c >= '０' && c <= '９');
    }

    private static boolean isLetter(int c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= 'ａ' && c <= 'ｚ') || (c >= 'Ａ' && c <= 'Ｚ');
    }
}
