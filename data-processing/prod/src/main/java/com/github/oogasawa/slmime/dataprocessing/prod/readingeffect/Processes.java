package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Checker;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.ReadingCleaner;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Segmenter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BinaryOperator;

/**
 * The four processes that make table 2 from table 1, and so on up to table 5. An object is used by one thread, because
 * the Sudachi tokenizer behind it is not thread-safe.
 */
final class Processes {

    /** The longest headword looked up, as in {@link Checker}. */
    private static final int LONGEST_WORD = 12;

    /**
     * The tables of the dictionaries, shared by all threads.
     *
     * @param jmdictChars the readings of the headwords of JMdict that are one character
     * @param jmdictWords the readings of the longer headwords of JMdict
     * @param kanjidic the readings of each kanji in KANJIDIC2
     * @param both KANJIDIC2 and the one-character headwords of JMdict together
     */
    record Dictionaries(Map<Integer, Set<Checker.Reading>> jmdictChars, Map<String, Set<String>> jmdictWords,
            Map<Integer, Set<Checker.Reading>> kanjidic, Map<Integer, Set<Checker.Reading>> both) {

        static Dictionaries load(Path kanjidicFile, Path jmdictFile) throws IOException {
            Map<Integer, Set<Checker.Reading>> chars = new HashMap<>();
            for (String line : Files.readAllLines(jmdictFile, StandardCharsets.UTF_8)) {
                String[] columns = line.split("\t", -1);
                if (columns.length >= 2 && columns[1].codePointCount(0, columns[1].length()) == 1
                        && Checker.isKanji(columns[1].codePointAt(0))) {
                    chars.computeIfAbsent(columns[1].codePointAt(0), k -> new HashSet<>())
                            .add(new Checker.Reading(Checker.hiragana(columns[0]), "word"));
                }
            }
            return of(chars, Checker.loadWords(jmdictFile), Checker.loadReadings(kanjidicFile));
        }

        static Dictionaries of(Map<Integer, Set<Checker.Reading>> jmdictChars, Map<String, Set<String>> jmdictWords,
                Map<Integer, Set<Checker.Reading>> kanjidic) {
            Map<Integer, Set<Checker.Reading>> both = new HashMap<>(kanjidic);
            jmdictChars.forEach((c, readings) -> both.merge(c, readings, (a, b) -> {
                Set<Checker.Reading> union = new HashSet<>(a);
                union.addAll(b);
                return union;
            }));
            return new Dictionaries(jmdictChars, jmdictWords, kanjidic, both);
        }
    }

    private final Dictionaries dictionaries;
    private final ReadingCleaner cleaner;

    Processes(Dictionaries dictionaries, Segmenter segmenter) {
        this.dictionaries = dictionaries;
        this.cleaner = new ReadingCleaner(dictionaries.kanjidic(), dictionaries.jmdictWords(), segmenter);
    }

    /** The five readings of a sentence: as the models wrote them, then after each process in turn. */
    List<Sentence> all(Sentence raw) {
        Sentence mechanical = mechanical(raw);
        Sentence jmdict = jmdict(mechanical);
        Sentence kanjidic = kanjidic(jmdict);
        return List.of(raw, mechanical, jmdict, kanjidic, sudachi(kanjidic));
    }

    Sentence mechanical(Sentence s) {
        return new Sentence(s.number(), s.text(), mechanical(s.text(), s.gemma()), mechanical(s.text(), s.qwen()));
    }

    private static Sentence.Reading mechanical(List<String> text, Sentence.Reading reading) {
        if (reading.parts() == null) {
            return new Sentence.Reading(null, MechanicalCleaner.plain(reading.raw()));
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < text.size(); i++) {
            parts.add(MechanicalCleaner.clean(text.get(i), reading.part(i)));
        }
        return new Sentence.Reading(parts, "");
    }

    /** Where the readings differ and JMdict can make only one of them, the other is replaced with it. */
    Sentence jmdict(Sentence s) {
        return agree(s, (text, readings) -> {
            String[] pair = readings.split("\t", -1);
            if (!covered(text)) {
                return null;
            }
            return onlyOne(text, pair[0], pair[1], dictionaries.jmdictChars());
        });
    }

    /** As {@link #jmdict}, with KANJIDIC2 added, for the bunsetsu of which JMdict could make neither reading. */
    Sentence kanjidic(Sentence s) {
        return agree(s, (text, readings) -> {
            String[] pair = readings.split("\t", -1);
            if (readable(text, pair[0], dictionaries.jmdictChars())
                    || readable(text, pair[1], dictionaries.jmdictChars())) {
                return null;
            }
            return onlyOne(text, pair[0], pair[1], dictionaries.both());
        });
    }

    /** Applies {@code choose} to the bunsetsu with kanji whose readings differ; null keeps both. */
    private static Sentence agree(Sentence s, BinaryOperator<String> choose) {
        if (!s.aligned()) {
            return s;
        }
        List<String> gemma = new ArrayList<>(s.gemma().parts());
        List<String> qwen = new ArrayList<>(s.qwen().parts());
        for (int i = 0; i < s.text().size(); i++) {
            if (gemma.get(i).equals(qwen.get(i)) || !Checker.hasKanji(s.text().get(i))) {
                continue;
            }
            String chosen = choose.apply(s.text().get(i), gemma.get(i) + "\t" + qwen.get(i));
            if (chosen != null) {
                gemma.set(i, chosen);
                qwen.set(i, chosen);
            }
        }
        return new Sentence(s.number(), s.text(), new Sentence.Reading(gemma, ""), new Sentence.Reading(qwen, ""));
    }

    private String onlyOne(String text, String a, String b, Map<Integer, Set<Checker.Reading>> chars) {
        boolean first = readable(text, a, chars);
        boolean second = readable(text, b, chars);
        if (first == second) {
            return null;
        }
        return first ? a : b;
    }

    private boolean readable(String text, String reading, Map<Integer, Set<Checker.Reading>> chars) {
        return !reading.isEmpty() && Checker.readable(text, reading, chars, dictionaries.jmdictWords());
    }

    /** True if every kanji of the text is in some headword of JMdict that the text holds. */
    boolean covered(String text) {
        int[] c = text.codePoints().toArray();
        boolean[] in = new boolean[c.length];
        for (int i = 0; i < c.length; i++) {
            if (dictionaries.jmdictChars().containsKey(c[i]) || (c[i] == '々' && i > 0 && in[i - 1])) {
                in[i] = true;
            }
            for (int n = 2; n <= Math.min(LONGEST_WORD, c.length - i); n++) {
                if (dictionaries.jmdictWords().containsKey(new String(c, i, n))) {
                    java.util.Arrays.fill(in, i, i + n, true);
                }
            }
        }
        for (int i = 0; i < c.length; i++) {
            if (Checker.isKanji(c[i]) && !in[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * The condition of {@code clean-readings}, for each model on its own: a reading that KANJIDIC2 and JMdict cannot
     * make is replaced with the reading that Sudachi gives from the whole sentence, if they can make that one.
     */
    Sentence sudachi(Sentence s) {
        return new Sentence(s.number(), s.text(), sudachi(s.text(), s.gemma()), sudachi(s.text(), s.qwen()));
    }

    private Sentence.Reading sudachi(List<String> text, Sentence.Reading reading) {
        if (reading.parts() == null) {
            return reading;
        }
        List<String> parts = new ArrayList<>(reading.parts());
        List<String> other = null;
        for (int i = 0; i < text.size(); i++) {
            if (Checker.readable(text.get(i), parts.get(i), dictionaries.kanjidic(), dictionaries.jmdictWords())) {
                continue;
            }
            if (other == null) {
                other = cleaner.sudachiReadings(text);
            }
            String candidate = other.get(i);
            if (candidate != null && !candidate.equals(parts.get(i))
                    && Checker.readable(text.get(i), candidate, dictionaries.kanjidic(), dictionaries.jmdictWords())) {
                parts.set(i, candidate);
            }
        }
        return new Sentence.Reading(parts, "");
    }
}
