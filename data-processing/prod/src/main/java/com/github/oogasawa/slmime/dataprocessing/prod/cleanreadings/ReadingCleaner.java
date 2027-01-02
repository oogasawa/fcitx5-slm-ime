package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Checker.Reading;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Port of {@code prep/clean_readings.py}: the per-chunk cleaning ({@code clean_file}, {@code sudachi_readings}).
 *
 * <p>For each bunsetsu of a pairs file whose reading {@link Checker} cannot make from its text, the reading that the
 * {@link Segmenter} gives for the whole sentence is used instead, if that is readable; a row that still has a bad
 * reading is marked {@code skip}.
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.CleanReadingsOp} uses it. A cleaner keeps only
 * its tables and its analyzer, so it can be used by one thread at a time (a Sudachi tokenizer is not thread-safe);
 * use one cleaner for each thread.
 *
 * <p>Example: the row {@code とうきょうに|いく TAB 東京に|行く} with the readings tables that allow {@code とうきょう}
 * is left as it is; if the first reading were one that the tables cannot make, such as {@code おおさかに}, it is
 * replaced when Sudachi reads {@code 東京に} as {@code とうきょうに}.
 */
public final class ReadingCleaner {
    /** The readings of each kanji code point. */
    private final Map<Integer, Set<Reading>> readings;
    /** The readings of each word. */
    private final Map<String, Set<String>> words;
    /** The analyzer that gives the second opinion on a reading. */
    private final Segmenter segmenter;

    /**
     * Makes a cleaner.
     *
     * @param readings  the readings of each kanji
     * @param words     the readings of each word
     * @param segmenter the morphological analyzer
     */
    public ReadingCleaner(Map<Integer, Set<Reading>> readings, Map<String, Set<String>> words, Segmenter segmenter) {
        this.readings = readings;
        this.words = words;
        this.segmenter = segmenter;
    }

    /**
     * clean_readings.clean_file: reads {@code path}, writes {@code outPath} (UTF-8, "\n"). A run that stops leaves a
     * partial file there; {@code CleanReadingsOp} gives a temporary name for this reason.
     *
     * <p>The header row and rows with fewer than two columns are copied. Every other row is written with its reading
     * in hiragana (katakana are converted, also in the rows that need no correction) and with four columns, and with a fifth column {@code skip} when a bad reading could not be replaced. The whole input file is
     * read into memory.
     *
     * @param path    the pairs file to clean
     * @param outPath the file to write
     * @param name    the chunk name given to each change
     * @return the counts and the changes
     * @throws IOException if a file cannot be read or written
     */
    public Result cleanFile(Path path, Path outPath, String name) throws IOException {
        Map<String, Long> counts = newCounts();
        List<Change> changes = new ArrayList<>();
        List<String> lines = readLines(path);
        try (BufferedWriter out = new BufferedWriter(
                new OutputStreamWriter(Files.newOutputStream(outPath), StandardCharsets.UTF_8))) {
            for (int row = 0; row < lines.size(); row++) {
                String line = lines.get(row);
                String stripped = line.endsWith("\n") ? line.substring(0, line.length() - 1) : line;
                List<String> columns = split(stripped, '\t');
                if (columns.size() < 2 || columns.get(0).equals("hiragana")) {
                    out.write(line);
                    continue;
                }
                counts.merge("rows", 1L, Long::sum);
                columns.set(0, Checker.hiragana(columns.get(0)));
                List<String> readingList = split(columns.get(0), '|');
                List<String> textList = split(columns.get(1), '|');
                boolean whole;
                if (readingList.size() != textList.size()) {
                    // no bunsetsu to compare: the whole sentence
                    readingList = new ArrayList<>(List.of(String.join("", readingList)));
                    textList = new ArrayList<>(List.of(String.join("", textList)));
                    whole = true;
                } else {
                    whole = false;
                }
                List<Integer> bad = new ArrayList<>();
                for (int i = 0; i < textList.size(); i++) {
                    if (!readable(textList.get(i), readingList.get(i))) {
                        bad.add(i);
                    }
                }
                counts.merge("bunsetsu", (long) textList.size(), Long::sum);
                counts.merge("ng", (long) bad.size(), Long::sum);
                boolean skip = false;
                if (!bad.isEmpty()) {
                    List<String> other = sudachiReadings(textList);
                    for (int i : bad) {
                        String candidate = other.get(i);
                        // a new reading of the whole sentence has no bunsetsu borders to train on: the row is
                        // skipped and its reading stays, so nothing is recorded or counted as fixed
                        if (!whole && candidate != null && !candidate.equals(readingList.get(i))
                                && readable(textList.get(i), candidate)) {
                            changes.add(new Change(name, row, i, readingList.get(i), candidate, textList.get(i)));
                            readingList.set(i, candidate);
                            counts.merge("fixed", 1L, Long::sum);
                        } else {
                            skip = true;
                        }
                    }
                    counts.merge("rows_changed", 1L, Long::sum);
                }
                List<String> out4 = new ArrayList<>(columns);
                if (!whole) {
                    out4.set(0, String.join("|", readingList));
                }
                while (out4.size() < 4) {
                    out4.add("");
                }
                out4 = new ArrayList<>(out4.subList(0, 4));
                if (skip) {
                    out4.add("skip");
                    counts.merge("rows_skipped", 1L, Long::sum);
                }
                out.write(String.join("\t", out4) + "\n");
            }
        }
        return new Result(counts, changes);
    }

    /**
     * Makes the counts of one chunk, all zero, in the key order of the Python dict.
     *
     * @return the counts
     */
    public static Map<String, Long> newCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String key : List.of("rows", "bunsetsu", "ng", "fixed", "rows_changed", "rows_skipped")) {
            counts.put(key, 0L);
        }
        return counts;
    }

    /**
     * Tells whether the reading can be made from the text, by the tables of this cleaner.
     *
     * @param text the text of a bunsetsu
     * @param reading the reading of the bunsetsu
     * @return true if {@link Checker#readable} accepts it
     */
    private boolean readable(String text, String reading) {
        return Checker.readable(text, reading, readings, words);
    }

    /**
     * Reads the lines of a file as Python's text mode does: strict UTF-8, universal newlines; lines keep "\n".
     *
     * @param path the file
     * @return the lines, each with its line feed (absent only on an unterminated last line)
     * @throws IOException if the file cannot be read or is not valid UTF-8
     */
    static List<String> readLines(Path path) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        String content;
        try {
            content = decoder.decode(ByteBuffer.wrap(Files.readAllBytes(path))).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("not valid UTF-8: " + path, e);
        }
        content = content.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        int from = 0;
        while (from < content.length()) {
            int nl = content.indexOf('\n', from);
            int to = nl < 0 ? content.length() : nl + 1;
            lines.add(content.substring(from, to));
            from = to;
        }
        return lines;
    }

    /**
     * Python's {@code str.split(sep)} for a one-character separator.
     *
     * @param s the text
     * @param separator the separator
     * @return the parts, empty parts included; the text itself if it has no separator
     */
    private static List<String> split(String s, char separator) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        while (true) {
            int at = s.indexOf(separator, from);
            if (at < 0) {
                parts.add(s.substring(from));
                return parts;
            }
            parts.add(s.substring(from, at));
            from = at + 1;
        }
    }

    /**
     * The reading of every bunsetsu by Sudachi, from the whole sentence; null where a word crosses a border of the
     * bunsetsu or has no reading. Words without kanji are written as they stand, with katakana turned into hiragana.
     *
     * @param texts the bunsetsu of a sentence, in order
     * @return one reading for each bunsetsu, in hiragana, or null where no reading could be made; all null if
     *     Sudachi cannot analyze the sentence
     */
    public List<String> sudachiReadings(List<String> texts) {
        StringBuilder joined = new StringBuilder();
        int n = texts.size();
        int[] ends = new int[n];
        for (int i = 0; i < n; i++) {
            joined.append(texts.get(i));
            ends[i] = joined.length();
        }
        String sentence = joined.toString();
        List<StringBuilder> pieces = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            pieces.add(new StringBuilder());
        }
        boolean[] broken = new boolean[n];
        List<Segmenter.Token> tokens;
        try {
            tokens = segmenter.tokenize(sentence);
        } catch (IllegalStateException e) {
            // Sudachi cannot build a lattice for some symbol runs (e.g. "( ˘ω˘ )"); no bunsetsu gets a reading
            List<String> none = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                none.add(null);
            }
            return none;
        }
        int bunsetsu = 0;
        for (Segmenter.Token m : tokens) {
            int begin = m.begin();
            int end = m.end();
            String surface = m.surface();
            while (bunsetsu < n && begin >= ends[bunsetsu]) {
                bunsetsu++;
            }
            if (bunsetsu >= n) {
                break;
            }
            if (end > ends[bunsetsu]) {
                // a word over the border: neither bunsetsu gets a reading
                broken[bunsetsu] = true;
                int last = bunsetsu;
                while (last < n && end > ends[last]) {
                    last++;
                    if (last < n) {
                        broken[last] = true;
                    }
                }
                continue;
            }
            if (Checker.hasKanji(surface)) {
                String reading = Checker.hiragana(m.readingForm());
                if (Checker.hasKanji(reading) || reading.isEmpty()) {
                    broken[bunsetsu] = true;
                    continue;
                }
                pieces.get(bunsetsu).append(reading);
            } else {
                pieces.get(bunsetsu).append(Checker.hiragana(surface));
            }
        }
        List<String> result = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            result.add(broken[i] ? null : pieces.get(i).toString());
        }
        return result;
    }

    /**
     * One replaced reading: chunk, row, bunsetsu, old reading, new reading, kanji.
     *
     * @param chunk the name of the chunk
     * @param row the index of the row in the file, counting the header as 0
     * @param bunsetsu the index of the bunsetsu in the row, from 0
     * @param oldReading the reading that was replaced
     * @param newReading the reading that replaced it
     * @param text the text of the bunsetsu
     */
    public record Change(String chunk, int row, int bunsetsu, String oldReading, String newReading, String text) {
        /**
         * Formats the change as one tab-separated line.
         *
         * @return the line, ending with a newline
         */
        public String line() {
            return String.join("\t", chunk, Integer.toString(row), Integer.toString(bunsetsu), oldReading,
                    newReading, text) + "\n";
        }
    }

    /**
     * The outcome of cleaning one file: its counts and the readings that were replaced.
     *
     * @param counts the counts, with the keys of {@link #newCounts()}
     * @param changes the readings that were replaced, in order
     */
    public record Result(Map<String, Long> counts, List<Change> changes) {
    }

}
