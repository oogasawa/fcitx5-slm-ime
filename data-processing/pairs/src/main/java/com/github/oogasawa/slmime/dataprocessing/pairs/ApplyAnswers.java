package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

/**
 * The command {@code apply-answers}: writes a benchmark with the readings that were chosen in the table of
 * {@link CompareReadings}, and writes the evaluation lines of the old benchmark again with the new readings.
 *
 * <p>Usage: {@code java -cp pairs-VERSION.jar com.github.oogasawa.slmime.dataprocessing.pairs.ApplyAnswers TABLE
 * BENCHMARK READINGS OUT_BENCHMARK EVAL OUT_EVAL}. BENCHMARK is the old benchmark, rows
 * {@code reading TAB text TAB ...} under a header, bunsetsu separated by {@code |}. READINGS is a file of the same
 * form with the same rows, whose readings are the ones the table was made from (the first name). OUT_BENCHMARK gets
 * BENCHMARK with only the reading column replaced: the reading of READINGS, and in the places of TABLE the reading
 * named by {@code answer} (1 or 2 for that column, 0 for the column {@code reading}).
 *
 * <p>EVAL has one line {@code context U+001F reading TAB target} for some of the rows of BENCHMARK, in the order of
 * the rows: reading and target are a run of consecutive bunsetsu of one row, and context is the end of the text
 * before that run. The reading of a line is the reading of BENCHMARK with katakana turned into hiragana, as the
 * program that cut the lines wrote it. Every line is matched to its row and run by these three, never by a guess, and OUT_EVAL gets the
 * same line with the new reading of the same bunsetsu. A line that matches no row, or whose matches do not agree on
 * the new reading, is listed and keeps its old reading.
 *
 * <p>The exit code is 0 when everything is written and checked, 1 when the files are written but some bunsetsu has
 * an empty reading or some line of EVAL could not be matched, and 2 for wrong arguments or inputs that do not
 * match (nothing is written then).
 */
public final class ApplyAnswers {

    /** Logger of this class. */
    private static final Logger LOG = Logger.getLogger(ApplyAnswers.class.getName());

    /** The character between the context and the reading of an evaluation line. */
    private static final char SEP = '\u001f';

    /** Not used; the class only has static methods. */
    private ApplyAnswers() {
    }

    /**
     * One sentence of the benchmark.
     *
     * @param columns the columns of the row; column 0 is the reading, column 1 the text
     * @param kanji the bunsetsu of the text
     * @param oldReading the bunsetsu of the old reading, with katakana turned into hiragana
     * @param newReading the bunsetsu of the new reading, filled in by {@link #apply}
     * @param start the position of the sentence in the text of all sentences without {@code |}
     */
    record Sentence(String[] columns, String[] kanji, String[] oldReading, String[] newReading, int start) {
    }

    /**
     * What one evaluation line matches in one sentence.
     *
     * @param row the index of the sentence, from 0
     * @param newReading the new reading of the matched run; {@code null} when runs of the sentence disagree
     */
    record Match(int row, String newReading) {
    }

    /**
     * The counts and the lines that could not be matched.
     *
     * @param lines the evaluation lines with the new readings
     * @param problems one message for every line that was not matched
     * @param changed the number of lines whose reading changed
     * @param notUnique the number of lines that could belong to more than one row, all with the same new reading
     */
    record Aligned(List<String> lines, List<String> problems, int changed, int notUnique) {
    }

    /**
     * Runs the command; see the class comment for the arguments.
     *
     * @param args the arguments
     * @throws IOException if a file cannot be read or written
     */
    public static void main(String[] args) throws IOException {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    /**
     * Runs the command of {@link #main}.
     *
     * @param args the arguments
     * @return the exit code
     * @throws IOException if a file cannot be read or written
     */
    static int run(String[] args) throws IOException {
        if (args.length != 6) {
            LOG.severe("usage: ApplyAnswers TABLE BENCHMARK READINGS OUT_BENCHMARK EVAL OUT_EVAL");
            return 2;
        }
        List<String> benchmark = lines(Path.of(args[1]));
        List<String> readings = lines(Path.of(args[2]));
        List<String> table = lines(Path.of(args[0]));
        List<Sentence> sentences;
        int applied;
        try {
            sentences = sentences(benchmark, readings);
            applied = apply(table.subList(1, table.size()), sentences);
        } catch (IllegalArgumentException e) {
            LOG.severe(e.getMessage());
            return 2;
        }

        List<String> out = new ArrayList<>();
        out.add(benchmark.get(0));
        int changed = 0;
        int changedBeyondKana = 0;
        List<Integer> empty = new ArrayList<>();
        for (int r = 0; r < sentences.size(); r++) {
            Sentence s = sentences.get(r);
            String[] columns = s.columns().clone();
            String reading = String.join("|", s.newReading());
            if (!reading.equals(columns[0])) {
                changed++;
                if (!CompareReadings.normal(reading).equals(CompareReadings.normal(columns[0]))) {
                    changedBeyondKana++;
                }
            }
            if (hasEmpty(s)) {
                empty.add(r + 1);
            }
            columns[0] = reading;
            out.add(String.join("\t", columns));
        }
        write(Path.of(args[3]), out);

        Aligned aligned = align(lines(Path.of(args[4])), sentences);
        write(Path.of(args[5]), aligned.lines());

        System.out.println("sentences: " + sentences.size() + ", table rows applied: " + applied
                + ", sentences with a changed reading: " + changed
                + " (other than katakana to hiragana: " + changedBeyondKana + ")");
        System.out.println("evaluation lines: " + aligned.lines().size() + ", changed: " + aligned.changed()
                + ", not matched: " + aligned.problems().size()
                + ", more than one possible row with the same reading: " + aligned.notUnique());
        System.out.println("sentences with an empty reading: " + empty.size() + (empty.isEmpty() ? "" : " " + empty));
        aligned.problems().forEach(System.out::println);
        return empty.isEmpty() && aligned.problems().isEmpty() ? 0 : 1;
    }

    /**
     * Reads the lines of a file; only {@code \n} ends a line, so that writing them back gives the same bytes.
     *
     * @param path the file
     * @return the lines without the {@code \n}
     * @throws IOException if the file cannot be read
     */
    static List<String> lines(Path path) throws IOException {
        String text = Files.readString(path, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>(Arrays.asList(text.split("\n", -1)));
        if (lines.get(lines.size() - 1).isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        return lines;
    }

    /**
     * Writes lines, each ended with {@code \n}.
     *
     * @param path the file
     * @param lines the lines
     * @throws IOException if the file cannot be written
     */
    private static void write(Path path, List<String> lines) throws IOException {
        Files.writeString(path, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    /**
     * Builds the sentences from the old benchmark and the file of readings.
     *
     * @param benchmark the lines of the benchmark, with the header
     * @param readings the lines of the readings, with the header
     * @return the sentences, whose new reading is the one of {@code readings}
     * @throws IllegalArgumentException if the two do not have the same rows, or a reading is not cut like its text
     */
    static List<Sentence> sentences(List<String> benchmark, List<String> readings) {
        if (benchmark.size() != readings.size()) {
            throw new IllegalArgumentException("the benchmark has " + benchmark.size() + " lines, the readings "
                    + readings.size());
        }
        List<Sentence> sentences = new ArrayList<>();
        int start = 0;
        for (int r = 1; r < benchmark.size(); r++) {
            String[] old = benchmark.get(r).split("\t", -1);
            String[] given = readings.get(r).split("\t", -1);
            if (old.length < 2 || given.length < 2 || !old[1].equals(given[1])) {
                throw new IllegalArgumentException("row " + r + ": the two files have different texts");
            }
            String[] kanji = old[1].split("\\|", -1);
            String[] oldReading = hiragana(old[0]).split("\\|", -1);
            String[] newReading = given[0].split("\\|", -1);
            if (oldReading.length != kanji.length || newReading.length != kanji.length) {
                throw new IllegalArgumentException("row " + r + ": the reading is not cut like the text");
            }
            sentences.add(new Sentence(old, kanji, oldReading, newReading, start));
            start += String.join("", kanji).length();
        }
        return sentences;
    }

    /**
     * Turns the katakana of a text (U+30A1 to U+30F6) into hiragana, as the evaluation lines were made.
     *
     * @param text the text
     * @return the converted text
     */
    static String hiragana(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(c >= '\u30A1' && c <= '\u30F6' ? (char) (c - 0x60) : c);
        }
        return sb.toString();
    }

    /**
     * Puts the answers of the table into the new readings. Every row of the table must be used.
     *
     * @param rows the rows of the table, without the header
     * @param sentences the sentences, changed in place
     * @return the number of rows applied
     * @throws IllegalArgumentException if a row names no such place, has no answer, has another text than the place,
     *     its reading is not cut like the place, or two rows name the same bunsetsu
     */
    static int apply(List<String> rows, List<Sentence> sentences) {
        Set<String> done = new LinkedHashSet<>();
        int applied = 0;
        for (int i = 0; i < rows.size(); i++) {
            String[] c = rows.get(i).split("\t", -1);
            String where = "table line " + (i + 2) + ": ";
            if (c.length < 7) {
                throw new IllegalArgumentException(where + "fewer than 7 columns");
            }
            int row = Integer.parseInt(c[0]);
            String[] range = c[1].split("-", 2);
            int from = Integer.parseInt(range[0]) - 1;
            int to = range.length == 1 ? from + 1 : Integer.parseInt(range[1]);
            if (row < 1 || row > sentences.size()) {
                throw new IllegalArgumentException(where + "no such sentence");
            }
            Sentence s = sentences.get(row - 1);
            if (from < 0 || to > s.kanji().length || from >= to
                    || !String.join("|", Arrays.copyOfRange(s.kanji(), from, to)).equals(value(c[2]))) {
                throw new IllegalArgumentException(where + "the part is not at that place of the sentence");
            }
            String chosen = switch (c[5].strip()) {
                case "1" -> value(c[3]);
                case "2" -> value(c[4]);
                case "0" -> value(c[6]);
                default -> throw new IllegalArgumentException(where + "the answer is not 0, 1 or 2: " + c[5]);
            };
            String[] parts = chosen.split("\\|", -1);
            if (chosen.isBlank() || parts.length != to - from) {
                throw new IllegalArgumentException(where + "the reading is not cut like the part: " + chosen);
            }
            for (int b = from; b < to; b++) {
                if (!done.add(row + ":" + b)) {
                    throw new IllegalArgumentException(where + "a bunsetsu is answered twice");
                }
                s.newReading()[b] = parts[b - from];
            }
            applied++;
        }
        return applied;
    }

    /**
     * Reads a value written by {@link CompareReadings#field}.
     *
     * @param field the field of the table
     * @return the value without the surrounding quotes, with doubled quotes made single
     */
    static String value(String field) {
        if (field.length() >= 2 && field.startsWith("\"") && field.endsWith("\"")) {
            return field.substring(1, field.length() - 1).replace("\"\"", "\"");
        }
        return field;
    }

    /**
     * Tells whether a sentence has a bunsetsu with text but without a new reading.
     *
     * @param s the sentence
     * @return true if such a bunsetsu exists
     */
    private static boolean hasEmpty(Sentence s) {
        for (int i = 0; i < s.kanji().length; i++) {
            if (s.newReading()[i].isBlank() && !s.kanji()[i].isBlank()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Finds the runs of one sentence that an evaluation line matches.
     *
     * @param sentences all sentences
     * @param text the text of all sentences without {@code |}
     * @param r the index of the sentence
     * @param context the context of the line
     * @param reading the reading of the line
     * @param target the text of the line, with {@code |}
     * @return the match, or {@code null} if no run of the sentence matches
     */
    private static Match match(List<Sentence> sentences, CharSequence text, int r, String context, String reading,
            String target) {
        Sentence s = sentences.get(r);
        int size = (int) target.chars().filter(ch -> ch == '|').count() + 1;
        Set<String> found = new LinkedHashSet<>();
        int before = s.start();
        for (int from = 0; from + size <= s.kanji().length; from++) {
            if (String.join("|", Arrays.copyOfRange(s.kanji(), from, from + size)).equals(target)
                    && String.join("", Arrays.copyOfRange(s.oldReading(), from, from + size)).equals(reading)
                    && endsWith(text, before, context)) {
                found.add(String.join("", Arrays.copyOfRange(s.newReading(), from, from + size)));
            }
            before += s.kanji()[from].length();
        }
        if (found.isEmpty()) {
            return null;
        }
        return new Match(r, found.size() == 1 ? found.iterator().next() : null);
    }

    /**
     * Tells whether the first {@code end} chars of a text end with a suffix.
     *
     * @param text the text
     * @param end the length of the part of the text that is looked at
     * @param suffix the suffix
     * @return true if they do
     */
    private static boolean endsWith(CharSequence text, int end, String suffix) {
        int from = end - suffix.length();
        if (from < 0) {
            return false;
        }
        for (int i = 0; i < suffix.length(); i++) {
            if (text.charAt(from + i) != suffix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Matches the evaluation lines to the sentences and replaces their readings.
     *
     * <p>The lines are in the order of the sentences, at most one line for a sentence. Every line is given the first
     * sentence that it can have when the lines are matched from the start, and the last one when they are matched
     * from the end. When both are the same for every line, there is only one way to match them in order.
     *
     * @param eval the evaluation lines
     * @param sentences the sentences
     * @return the new lines and what could not be matched
     */
    static Aligned align(List<String> eval, List<Sentence> sentences) {
        StringBuilder text = new StringBuilder();
        for (Sentence s : sentences) {
            text.append(String.join("", s.kanji()));
        }
        int n = eval.size();
        String[][] keys = new String[n][];
        for (int i = 0; i < n; i++) {
            String line = eval.get(i);
            int sep = line.lastIndexOf(SEP);
            int tab = line.indexOf('\t', sep + 1);
            if (sep >= 0 && tab >= 0) {
                keys[i] = new String[] {line.substring(0, sep), line.substring(sep + 1, tab), line.substring(tab + 1)};
            }
        }
        Match[] first = new Match[n];
        int next = 0;
        for (int i = 0; i < n; i++) {
            for (int r = next; keys[i] != null && first[i] == null && r < sentences.size(); r++) {
                first[i] = match(sentences, text, r, keys[i][0], keys[i][1], keys[i][2]);
            }
            if (first[i] != null) {
                next = first[i].row() + 1;
            }
        }
        Match[] last = new Match[n];
        int previous = sentences.size() - 1;
        for (int i = n - 1; i >= 0; i--) {
            for (int r = previous; first[i] != null && last[i] == null && r >= first[i].row(); r--) {
                last[i] = match(sentences, text, r, keys[i][0], keys[i][1], keys[i][2]);
            }
            if (last[i] != null) {
                previous = last[i].row() - 1;
            }
        }
        List<String> out = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int changed = 0;
        int notUnique = 0;
        for (int i = 0; i < n; i++) {
            String problem = null;
            String reading = null;
            if (first[i] == null || last[i] == null) {
                problem = "no row has this context, reading and target in order";
            } else {
                Set<String> readings = new LinkedHashSet<>();
                boolean unclear = first[i].newReading() == null;
                readings.add(first[i].newReading());
                for (int r = first[i].row() + 1; r <= last[i].row(); r++) {
                    Match m = match(sentences, text, r, keys[i][0], keys[i][1], keys[i][2]);
                    if (m != null) {
                        unclear |= m.newReading() == null;
                        readings.add(m.newReading());
                    }
                }
                if (unclear || readings.size() != 1) {
                    problem = "rows " + (first[i].row() + 1) + " to " + (last[i].row() + 1)
                            + " match and give different readings";
                } else {
                    reading = readings.iterator().next();
                    notUnique += first[i].row() == last[i].row() ? 0 : 1;
                }
            }
            if (problem != null) {
                problems.add("evaluation line " + (i + 1) + ": " + problem);
                out.add(eval.get(i));
                continue;
            }
            changed += reading.equals(keys[i][1]) ? 0 : 1;
            out.add(keys[i][0] + SEP + reading + "\t" + keys[i][2]);
        }
        return new Aligned(out, problems, changed, notUnique);
    }
}
