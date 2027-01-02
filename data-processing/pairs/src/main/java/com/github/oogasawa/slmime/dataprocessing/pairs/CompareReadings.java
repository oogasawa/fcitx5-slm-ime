package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * The command {@code compare-readings}: compares the readings that several models gave to the same rows of a
 * benchmark, and writes the rows whose readings differ to a table that a person fills in.
 *
 * <p>Usage: {@code java -cp pairs-VERSION.jar com.github.oogasawa.slmime.dataprocessing.pairs.CompareReadings OUT_FILE
 * NAME=PATH NAME=PATH...}. A PATH is a file of rows {@code reading TAB text ...} under a header, or a directory whose
 * {@code *_pairs.tsv} files, in name order, are such files (the pieces of {@link ReadKanji}). Every PATH must have the
 * same number of rows with the same text in the same order. Two readings are the same when they are equal after
 * white space and {@code |} are removed, NFKC is applied and katakana is turned into hiragana; an empty reading is
 * different from every reading.
 *
 * <p>OUT_FILE gets, under a header, one row for every place that a person has to check, in the order of the benchmark:
 * {@code row TAB bunsetsu TAB part TAB reading of each NAME TAB answer TAB reading TAB sentence}. {@code row} is the
 * number of the sentence in the benchmark (1 is the row under the header), {@code bunsetsu} is the number of the
 * bunsetsu in the sentence ({@code 3}, or {@code 3-7} for several), {@code part} is their text, and {@code sentence}
 * is the whole sentence with the part in brackets. The readings are written in hiragana, and a value with a double
 * quote is quoted as in CSV. A bunsetsu whose readings differ is one place. In a sentence that
 * has an empty reading every bunsetsu has to be checked; the neighbouring bunsetsu in which the other readings agree
 * are one place. The person writes into {@code answer} the number of the right reading (1 is the first NAME), or 0
 * when none is right and then the right reading into {@code reading}. The counts are printed.
 *
 * <p>The exit code is 0 when the table is written, and 2 for wrong arguments or inputs that do not match.
 */
public final class CompareReadings {

    /** Logger of this class. */
    private static final Logger LOG = Logger.getLogger(CompareReadings.class.getName());

    /** Not used; the class only has static methods. */
    private CompareReadings() {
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
        if (args.length < 3) {
            LOG.severe("usage: CompareReadings OUT_FILE NAME=PATH NAME=PATH...");
            return 2;
        }
        List<String> names = new ArrayList<>();
        List<List<String[]>> tables = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            int eq = args[i].indexOf('=');
            if (eq <= 0) {
                LOG.severe("not NAME=PATH: " + args[i]);
                return 2;
            }
            names.add(args[i].substring(0, eq));
            tables.add(rows(Path.of(args[i].substring(eq + 1))));
        }
        List<String[]> first = tables.get(0);
        for (int t = 1; t < tables.size(); t++) {
            List<String[]> other = tables.get(t);
            if (other.size() != first.size()) {
                LOG.severe(names.get(t) + " has " + other.size() + " rows, " + names.get(0) + " has " + first.size());
                return 2;
            }
            for (int r = 0; r < first.size(); r++) {
                if (!other.get(r)[1].equals(first.get(r)[1])) {
                    LOG.severe("row " + (r + 1) + " of " + names.get(t) + " has another text: " + other.get(r)[1]);
                    return 2;
                }
            }
        }
        List<String> out = new ArrayList<>();
        StringBuilder header = new StringBuilder("row\tbunsetsu\tpart");
        for (int t = 0; t < names.size(); t++) {
            header.append('\t').append(t + 1).append(' ').append(names.get(t));
        }
        out.add(header + "\tanswer\treading\tsentence");
        int differ = 0;
        int[] empty = new int[names.size()];
        for (int r = 0; r < first.size(); r++) {
            List<String> readings = new ArrayList<>();
            for (int t = 0; t < tables.size(); t++) {
                String reading = tables.get(t).get(r)[0];
                readings.add(reading);
                if (reading.isBlank()) {
                    empty[t]++;
                }
            }
            if (!allSame(readings)) {
                differ++;
                for (String place : places(first.get(r)[1], readings)) {
                    out.add((r + 1) + "\t" + place);
                }
            }
        }
        Files.write(Path.of(args[0]), out, StandardCharsets.UTF_8);
        StringBuilder counts = new StringBuilder();
        counts.append("rows: ").append(first.size()).append(", differ: ").append(differ)
                .append(", places: ").append(out.size() - 1);
        for (int t = 0; t < names.size(); t++) {
            counts.append(", empty ").append(names.get(t)).append(": ").append(empty[t]);
        }
        System.out.println(counts);
        return 0;
    }

    /**
     * Reads the rows of a file, or of the {@code *_pairs.tsv} files of a directory in name order, without the
     * headers.
     *
     * @param path the file or the directory
     * @return the rows, split at the tabs; every row has at least two columns
     * @throws IOException if a file cannot be read, or a row has fewer than two columns
     */
    static List<String[]> rows(Path path) throws IOException {
        List<Path> files;
        if (Files.isDirectory(path)) {
            try (Stream<Path> listing = Files.list(path)) {
                files = listing.filter(p -> p.getFileName().toString().endsWith("_pairs.tsv")).sorted().toList();
            }
        } else {
            files = List.of(path);
        }
        List<String[]> rows = new ArrayList<>();
        for (Path file : files) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String line : lines.subList(1, lines.size())) {
                String[] columns = line.split("\t", -1);
                if (columns.length < 2) {
                    throw new IOException("a row of " + file + " has fewer than 2 columns: " + line);
                }
                rows.add(columns);
            }
        }
        return rows;
    }

    /**
     * Brings a reading to the form in which readings are compared.
     *
     * @param reading the reading
     * @return the reading without white space and {@code |}, after NFKC, with katakana turned into hiragana
     */
    static String normal(String reading) {
        return hiragana(Normalizer.normalize(reading, Normalizer.Form.NFKC).replaceAll("[\\s|]", ""));
    }

    /**
     * Turns katakana into hiragana.
     *
     * @param text the text
     * @return the text with every katakana letter replaced by the hiragana letter of the same sound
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
     * Tells whether all readings are the same.
     *
     * @param readings the readings
     * @return true if no reading is blank and all are equal after {@link #normal}
     */
    static boolean allSame(List<String> readings) {
        Set<String> seen = new LinkedHashSet<>();
        for (String reading : readings) {
            if (reading.isBlank()) {
                return false;
            }
            seen.add(normal(reading));
        }
        return seen.size() == 1;
    }

    /**
     * Lists the places of a sentence that a person has to check; see the class comment.
     *
     * @param text the text, cut into bunsetsu with {@code |}
     * @param readings the readings, in the order of the names, cut in the same way or blank
     * @return the columns of every place from {@code bunsetsu} on, joined by tabs
     * @throws IllegalArgumentException if a reading that is not blank is cut into another number of bunsetsu
     */
    static List<String> places(String text, List<String> readings) {
        String[] segments = text.split("\\|", -1);
        List<String[]> cut = new ArrayList<>();
        boolean someBlank = false;
        for (String reading : readings) {
            String[] parts = reading.split("\\|", -1);
            if (reading.isBlank()) {
                someBlank = true;
                parts = new String[segments.length];
                Arrays.fill(parts, "");
            } else if (parts.length != segments.length) {
                throw new IllegalArgumentException("the reading is not cut like the text: " + text + " / " + reading);
            }
            cut.add(parts);
        }
        List<String> places = new ArrayList<>();
        int agreedFrom = 0;
        for (int i = 0; i < segments.length; i++) {
            Set<String> seen = new LinkedHashSet<>();
            for (int t = 0; t < cut.size(); t++) {
                if (!readings.get(t).isBlank()) {
                    seen.add(normal(cut.get(t)[i]));
                }
            }
            if (seen.size() > 1) {
                if (someBlank && agreedFrom < i) {
                    places.add(place(segments, cut, agreedFrom, i));
                }
                places.add(place(segments, cut, i, i + 1));
                agreedFrom = i + 1;
            }
        }
        if (someBlank && agreedFrom < segments.length) {
            places.add(place(segments, cut, agreedFrom, segments.length));
        }
        return places;
    }

    /**
     * Writes the columns of one place.
     *
     * @param segments the bunsetsu of the text
     * @param cut the bunsetsu of every reading
     * @param from the first bunsetsu of the place, from 0
     * @param to the bunsetsu after the place
     * @return the columns from {@code bunsetsu} on, joined by tabs; {@code answer} and {@code reading} are empty
     */
    private static String place(String[] segments, List<String[]> cut, int from, int to) {
        StringBuilder sb = new StringBuilder();
        sb.append(from + 1);
        if (to > from + 1) {
            sb.append('-').append(to);
        }
        sb.append('\t').append(field(String.join("|", Arrays.copyOfRange(segments, from, to))));
        for (String[] parts : cut) {
            String reading = String.join("|", Arrays.copyOfRange(parts, from, to));
            sb.append('\t').append(reading.replace("|", "").isBlank() ? "" : field(hiragana(reading)));
        }
        sb.append("\t\t\t").append(field(String.join("", Arrays.copyOfRange(segments, 0, from))
                + '\u3010' + String.join("", Arrays.copyOfRange(segments, from, to)) + '\u3011'
                + String.join("", Arrays.copyOfRange(segments, to, segments.length))));
        return sb.toString();
    }

    /**
     * Writes a value so that a spreadsheet reads it back as it is.
     *
     * @param value the value
     * @return the value, in double quotes with its own double quotes doubled when it has any
     */
    static String field(String value) {
        return value.indexOf('"') < 0 ? value : '"' + value.replace("\"", "\"\"") + '"';
    }
}
