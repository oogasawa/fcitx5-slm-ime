package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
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
 * different from every reading. OUT_FILE gets, under a header, one row for every row whose readings are not all the
 * same: {@code row TAB text TAB reading of each NAME TAB differences TAB correct}, where {@code row} is the number of
 * the row in the benchmark (1 is the row under the header), the differences list every bunsetsu whose readings differ
 * as {@code text(reading/reading/...)} in the order of the names (or {@code whole} when the readings are not cut into
 * the bunsetsu of the text), and {@code correct} is empty for the person to fill in. The counts are printed.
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
        out.add("row\ttext\t" + String.join("\t", names) + "\tdifferences\tcorrect");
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
                String text = first.get(r)[1];
                out.add((r + 1) + "\t" + text + "\t" + String.join("\t", readings) + "\t"
                        + differences(text, readings) + "\t");
            }
        }
        Files.write(Path.of(args[0]), out, StandardCharsets.UTF_8);
        StringBuilder counts = new StringBuilder();
        counts.append("rows: ").append(first.size()).append(", differ: ").append(out.size() - 1);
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
        String text = Normalizer.normalize(reading, Normalizer.Form.NFKC).replaceAll("[\\s|]", "");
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
     * Lists the bunsetsu whose readings differ.
     *
     * @param text the text, cut into bunsetsu with {@code |}
     * @param readings the readings, in the order of the names
     * @return {@code text(reading/reading/...)} for every bunsetsu whose readings are not all the same, joined by
     *     spaces; {@code whole} when some reading does not have the bunsetsu of the text
     */
    static String differences(String text, List<String> readings) {
        String[] segments = text.split("\\|", -1);
        List<String[]> cut = new ArrayList<>();
        for (String reading : readings) {
            String[] parts = reading.split("\\|", -1);
            if (parts.length != segments.length) {
                return "whole";
            }
            cut.add(parts);
        }
        List<String> listed = new ArrayList<>();
        for (int i = 0; i < segments.length; i++) {
            List<String> these = new ArrayList<>();
            for (String[] parts : cut) {
                these.add(parts[i]);
            }
            if (!allSame(these)) {
                listed.add(segments[i] + "(" + String.join("/", these) + ")");
            }
        }
        return String.join(" ", listed);
    }
}
