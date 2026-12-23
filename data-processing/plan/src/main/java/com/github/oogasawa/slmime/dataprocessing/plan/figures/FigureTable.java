package com.github.oogasawa.slmime.dataprocessing.plan.figures;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Makes the tables that the accuracy figures are drawn from: the rows of the chosen systems, taken from the metrics
 * tables of the benchmark tests, with the published name of each system in place of the internal one.
 */
final class FigureTable {

    /**
     * One line of the configuration file.
     *
     * @param system the name in the metrics table
     * @param name   the name shown in the figures
     * @param table  the place of the metrics table, {@code host:path}
     */
    record Source(String system, String name, String table) {
    }

    /** The benchmark on the Japanese Wikipedia, the only one of the official figures. */
    static final String WIKIPEDIA = "test-A";

    static final List<String> BENCHMARKS = List.of(WIKIPEDIA, "test-B");

    /* two scorings, and the row of all sentences with the five bands of the reading length for each */
    private static final int ROWS_PER_BENCHMARK = 12;

    private static final Pattern BENCHMARK_NAME = Pattern.compile("(?i)fineweb|wikipedia");

    private static final Pattern INTERNAL_NAME = Pattern.compile("(?i)strategy|test-[ab]");

    private FigureTable() {
    }

    /**
     * Stops if a text of an official figure has a word that must not be published.
     *
     * @param what the name of the text in the message
     * @param text the table or the SVG picture
     * @throws IllegalStateException if the name of a benchmark or an internal name is in it; the official figures
     *         have one benchmark, so it is not named
     */
    static void checkOfficialPicture(String what, String text) {
        if (BENCHMARK_NAME.matcher(text).find() || INTERNAL_NAME.matcher(text).find()) {
            throw new IllegalStateException(what + ": the name of a benchmark or an internal name is in an official figure");
        }
    }

    /**
     * Stops if a table for the official figures has a row of another benchmark than the Japanese Wikipedia.
     *
     * @param lines the table with its header
     */
    static void checkOfficialTable(List<String> lines) {
        int benchmark = column(lines.getFirst(), "benchmark");
        for (String line : lines.subList(1, lines.size())) {
            if (!line.split("\t", -1)[benchmark].equals(WIKIPEDIA)) {
                throw new IllegalStateException("a row of the official table is not of the Wikipedia: " + line);
            }
        }
    }

    private static int column(String header, String name) {
        int column = Arrays.asList(header.split("\t", -1)).indexOf(name);
        if (column < 0) {
            throw new IllegalStateException("no column '" + name + "' in: " + header);
        }
        return column;
    }

    /**
     * Collects the rows of the figures.
     *
     * @param sources    the systems, in the order of the legend
     * @param tables     the lines of every metrics table, by its place
     * @param benchmarks the benchmarks to take
     * @return the table with its header
     * @throws IllegalStateException if the tables differ in their columns or a system has not all of its rows
     */
    static List<String> merge(List<Source> sources, Map<String, List<String>> tables, List<String> benchmarks) {
        String header = tables.get(sources.getFirst().table()).getFirst();
        int system = column(header, "system");
        int benchmark = column(header, "benchmark");
        List<String> merged = new ArrayList<>(List.of(header));
        for (Source source : sources) {
            List<String> table = tables.get(source.table());
            if (!table.getFirst().equals(header)) {
                throw new IllegalStateException("the columns differ: " + source.table());
            }
            for (String wanted : benchmarks) {
                int before = merged.size();
                for (String line : table.subList(1, table.size())) {
                    String[] cells = line.split("\t", -1);
                    if (cells[system].equals(source.system()) && cells[benchmark].equals(wanted)) {
                        cells[system] = source.name();
                        merged.add(String.join("\t", cells));
                    }
                }
                int found = merged.size() - before;
                if (found != ROWS_PER_BENCHMARK) {
                    throw new IllegalStateException(source.system() + " has " + found + " rows of " + wanted + " in "
                            + source.table() + ", expected " + ROWS_PER_BENCHMARK);
                }
            }
        }
        return merged;
    }

    /**
     * Reads the configuration: comment lines, a header and one line per system.
     *
     * @param lines the lines of the file
     * @return the systems, in the order of the file
     * @throws IllegalStateException if a line is incomplete or shows an internal name
     */
    static List<Source> sources(List<String> lines) {
        List<String> rows = lines.stream().filter(l -> !l.isBlank() && !l.startsWith("#")).toList();
        if (rows.size() < 2 || !rows.getFirst().equals("system\tname\ttable")) {
            throw new IllegalStateException("the configuration needs the header 'system name table' and a system");
        }
        List<Source> sources = new ArrayList<>();
        for (String row : rows.subList(1, rows.size())) {
            String[] cells = row.split("\t", -1);
            if (cells.length != 3 || Arrays.stream(cells).anyMatch(String::isBlank) || !cells[2].contains(":")) {
                throw new IllegalStateException("not 'system name host:path': " + row);
            }
            if (INTERNAL_NAME.matcher(cells[1]).find()) {
                throw new IllegalStateException("an internal name would be shown in the figures: " + cells[1]);
            }
            sources.add(new Source(cells[0], cells[1], cells[2]));
        }
        return sources;
    }
}
