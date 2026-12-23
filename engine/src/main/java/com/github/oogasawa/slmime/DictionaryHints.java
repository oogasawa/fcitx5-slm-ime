package com.github.oogasawa.slmime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The words of the user dictionary that a typed reading holds. The model reads them in front of its source as
 * {@code reading=word reading=word ... SEP} and copies them where they fit. The words are those whose reading is a
 * stretch of the typed reading at least {@code shortest} kana long and that are at least {@code fewestChars}
 * characters long, the longest readings first, at most {@code most} of them, as in
 * engine/src/main/cpp/conversion/dictionary-hints.h and the training rows of the model.
 *
 * <p>A table is loaded once and not changed after, so that any thread may read it.</p>
 */
public final class DictionaryHints {

    /** The reading of a hint is at least this many kana long (as engine/src/main/cpp/conversion/dictionary-hints.h). */
    static final int SHORTEST_READING = 5;

    /** The word of a hint is at least this many characters long. */
    static final int FEWEST_WORD_CHARS = 3;

    /** How many words of the table one reading is given at most. */
    static final int MOST_HINTS = 10;

    private final Map<String, List<String>> words;

    /** The lengths of the readings of the words, in code points, the longest first. */
    private final int[] lengths;

    private final int most;

    private final int shortest;

    private DictionaryHints(Map<String, List<String>> words, int shortest, int most) {
        this.words = words;
        TreeSet<Integer> found = new TreeSet<>();
        for (String reading : words.keySet()) {
            int n = reading.codePointCount(0, reading.length());
            if (n >= shortest) {
                found.add(n);
            }
        }
        this.lengths = found.descendingSet().stream().mapToInt(Integer::intValue).toArray();
        this.most = most;
        this.shortest = shortest;
    }

    /**
     * Reads the user dictionary with the limits of the engine of version 2. A file that does not exist gives a table
     * without words.
     */
    public static DictionaryHints load(Path table) throws IOException {
        return Files.exists(table) ? load(table, SHORTEST_READING, FEWEST_WORD_CHARS, MOST_HINTS) : none();
    }

    /**
     * Reads a table of reading TAB word [TAB kind] lines, keeping the words of at least {@code fewestChars} characters
     * in the order of the file. A line that starts with # is a comment.
     */
    public static DictionaryHints load(Path table, int shortest, int fewestChars, int most) throws IOException {
        Map<String, List<String>> words = new HashMap<>();
        // Bytes that are not UTF-8 do not make the whole table unreadable
        new String(Files.readAllBytes(table), StandardCharsets.UTF_8).lines().forEach(line -> {
            String[] fields = line.split("\t");
            if (line.startsWith("#") || fields.length < 2) {
                return;
            }
            if (fields[1].codePointCount(0, fields[1].length()) >= fewestChars) {
                words.computeIfAbsent(fields[0], r -> new ArrayList<>()).add(fields[1]);
            }
        });
        return new DictionaryHints(words, shortest, most);
    }

    /** A table without words. */
    public static DictionaryHints none() {
        return new DictionaryHints(Map.of(), SHORTEST_READING, MOST_HINTS);
    }

    /** The words whose readings are stretches of the reading, the longest readings first. */
    public List<Hint> of(String reading) {
        int[] points = reading.codePoints().toArray();
        List<Hint> found = new ArrayList<>();
        for (int n : lengths) {
            for (int i = 0; i + n <= points.length; i++) {
                String stretch = new String(points, i, n);
                for (String word : words.getOrDefault(stretch, List.of())) {
                    if (found.stream().noneMatch(h -> h.word().equals(word))) {
                        found.add(new Hint(stretch, word));
                        if (found.size() == most) {
                            return found;
                        }
                    }
                }
            }
        }
        return found;
    }

    /** How many words the table holds that can be hints. */
    public int size() {
        return words.entrySet().stream()
                .filter(e -> e.getKey().codePointCount(0, e.getKey().length()) >= shortest)
                .mapToInt(e -> e.getValue().size()).sum();
    }

    /** A word of the dictionary, which the model copies. */
    public record Hint(String reading, String word) {
        @Override
        public String toString() {
            return reading + "=" + word;
        }
    }
}
