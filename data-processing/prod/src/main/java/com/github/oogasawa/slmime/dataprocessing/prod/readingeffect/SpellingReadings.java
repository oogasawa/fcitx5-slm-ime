package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The ways, made by rules, in which a run of digits or of Latin letters can be read in hiragana: a number as a number
 * or digit by digit, and letters by their names. Readings that the rules do not make, such as {@code ひとり} for
 * {@code 1人}, are not listed, so they are never turned back into digits.
 *
 * <p>A reading is a list of steps, each step a set of alternative strings; a reading matches when one alternative of
 * every step follows the other.
 */
final class SpellingReadings {

    private static final String[][] DIGITS = {
        {"ぜろ", "れい", "まる"}, {"いち"}, {"に", "にー"}, {"さん"}, {"よん", "し", "よ"},
        {"ご", "ごー"}, {"ろく"}, {"なな", "しち"}, {"はち"}, {"きゅう", "く"}};

    /** Endings that become っ before a counter or a unit. */
    private static final Map<String, List<String>> ASSIMILATED = Map.of("いち", List.of("いっ"), "ろく",
            List.of("ろっ"), "はち", List.of("はっ"), "じゅう", List.of("じゅっ", "じっ"), "ひゃく", List.of("ひゃっ"));

    private static final Map<Character, String> LETTERS = Map.ofEntries(
            Map.entry('a', "えー,えい"), Map.entry('b', "びー,びい"), Map.entry('c', "しー,しい"),
            Map.entry('d', "でぃー,でー"), Map.entry('e', "いー,いい"), Map.entry('f', "えふ"),
            Map.entry('g', "じー,じい"), Map.entry('h', "えいち,えっち"), Map.entry('i', "あい"),
            Map.entry('j', "じぇー,じぇい"), Map.entry('k', "けー,けい"), Map.entry('l', "える"),
            Map.entry('m', "えむ"), Map.entry('n', "えぬ"), Map.entry('o', "おー,おう"),
            Map.entry('p', "ぴー,ぴい"), Map.entry('q', "きゅー,きゅう"), Map.entry('r', "あーる"),
            Map.entry('s', "えす"), Map.entry('t', "てぃー,てー"), Map.entry('u', "ゆー,ゆう"),
            Map.entry('v', "ぶい,ぶぃ,ゔぃ,ゔい,ゔぃー,ぶいー"), Map.entry('w', "だぶりゅー,だぶりゅ"),
            Map.entry('x', "えっくす"), Map.entry('y', "わい"), Map.entry('z', "ぜっと,ずぃー,じー"));

    private SpellingReadings() {
    }

    /** The readings of a run of digits, which may hold {@code ,} and {@code .}; the run is in ASCII. */
    static List<List<Set<String>>> number(String run) {
        List<List<Set<String>>> readings = new ArrayList<>();
        String plain = run.replace(",", "");
        int dot = plain.indexOf('.');
        if (dot < 0) {
            List<Set<String>> positional = positional(plain);
            if (positional != null) {
                readings.add(positional);
            }
            readings.add(digitByDigit(plain));
        } else if (plain.indexOf('.', dot + 1) < 0) {
            List<Set<String>> positional = positional(plain.substring(0, dot));
            if (positional != null) {
                List<Set<String>> decimal = new ArrayList<>(positional);
                decimal.add(Set.of("てん"));
                decimal.addAll(digitByDigit(plain.substring(dot + 1)));
                readings.add(decimal);
            }
        }
        return readings;
    }

    /** The reading of a run of Latin letters by the names of the letters; the run is in ASCII. */
    static List<Set<String>> letters(String run) {
        List<Set<String>> steps = new ArrayList<>();
        for (char c : run.toCharArray()) {
            steps.add(Set.of(LETTERS.get(Character.toLowerCase(c)).split(",")));
        }
        return steps;
    }

    private static List<Set<String>> digitByDigit(String digits) {
        List<Set<String>> steps = new ArrayList<>();
        for (char c : digits.toCharArray()) {
            steps.add(assimilated(Set.of(DIGITS[c - '0'])));
        }
        return steps;
    }

    private static Set<String> assimilated(Set<String> alternatives) {
        Set<String> all = new LinkedHashSet<>(alternatives);
        for (String alternative : alternatives) {
            ASSIMILATED.forEach((end, changed) -> {
                if (alternative.endsWith(end)) {
                    for (String c : changed) {
                        all.add(alternative.substring(0, alternative.length() - end.length()) + c);
                    }
                }
            });
        }
        return all;
    }

    /** The reading as a number, or null for a number with a leading zero or more than 20 digits. */
    private static List<Set<String>> positional(String digits) {
        if (digits.isEmpty() || digits.length() > 20) {
            return null;
        }
        if (digits.equals("0")) {
            return List.of(Set.of("ぜろ", "れい"));
        }
        if (digits.charAt(0) == '0') {
            return null;
        }
        String[] units = {"", "まん", "おく", "ちょう", "けい"};
        List<Set<String>> steps = new ArrayList<>();
        int groups = (digits.length() + 3) / 4;
        String padded = "0".repeat(groups * 4 - digits.length()) + digits;
        for (int g = 0; g < groups; g++) {
            int value = Integer.parseInt(padded.substring(g * 4, g * 4 + 4));
            if (value == 0) {
                continue;
            }
            int unit = groups - 1 - g;
            group(value, steps);
            if (unit > 0) {
                if (unit >= 3) {
                    steps.set(steps.size() - 1, assimilated(steps.get(steps.size() - 1)));
                }
                steps.add(Set.of(units[unit]));
            }
        }
        steps.set(steps.size() - 1, assimilated(steps.get(steps.size() - 1)));
        return steps;
    }

    private static void group(int value, List<Set<String>> steps) {
        int thousands = value / 1000;
        int hundreds = value / 100 % 10;
        int tens = value / 10 % 10;
        int ones = value % 10;
        if (thousands > 0) {
            switch (thousands) {
                case 1 -> steps.add(Set.of("せん", "いっせん"));
                case 3 -> steps.add(Set.of("さんぜん"));
                case 8 -> steps.add(Set.of("はっせん"));
                default -> {
                    steps.add(Set.of(DIGITS[thousands]));
                    steps.add(Set.of("せん"));
                }
            }
        }
        if (hundreds > 0) {
            switch (hundreds) {
                case 1 -> steps.add(Set.of("ひゃく"));
                case 3 -> steps.add(Set.of("さんびゃく"));
                case 6 -> steps.add(Set.of("ろっぴゃく"));
                case 8 -> steps.add(Set.of("はっぴゃく"));
                default -> {
                    steps.add(Set.of(DIGITS[hundreds]));
                    steps.add(Set.of("ひゃく"));
                }
            }
        }
        if (tens > 0) {
            if (tens > 1) {
                steps.add(Set.of(DIGITS[tens]));
            }
            steps.add(Set.of("じゅう"));
        }
        if (ones > 0) {
            steps.add(Set.of(DIGITS[ones]));
        }
    }
}
