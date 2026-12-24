package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Cuts a table of hint words down to the words that occur in the correct texts of benchmark files, as if a user had
 * registered the words that the user writes.
 */
public final class AnswerHintTable {

    /** No instance is made; the only method is static. */
    private AnswerHintTable() {
    }

    /**
     * Writes the lines of a hint table whose word occurs in a correct text.
     *
     * @param hardWords  the table of {@code reading TAB word [TAB kind [TAB field]]} lines
     * @param benchmarks files of {@code source TAB target} rows; the correct text is the target without the bunsetsu
     *                   marks
     * @param out        the table to write
     * @return the number of lines written
     * @throws IOException if a file cannot be read or written
     */
    public static int write(Path hardWords, List<Path> benchmarks, Path out) throws IOException {
        List<String> lines = Files.readAllLines(hardWords, StandardCharsets.UTF_8);
        Set<String> words = new HashSet<>();
        TreeSet<Integer> lengths = new TreeSet<>();
        for (String line : lines) {
            String word = word(line);
            if (!word.isEmpty()) {
                words.add(word);
                lengths.add(word.length());
            }
        }
        Set<String> found = new HashSet<>();
        for (Path benchmark : benchmarks) {
            try (BufferedReader reader = Files.newBufferedReader(benchmark, StandardCharsets.UTF_8)) {
                String row;
                while ((row = reader.readLine()) != null) {
                    String answer = row.substring(row.indexOf('\t') + 1).replace("|", "");
                    for (int from = 0; from < answer.length(); from++) {
                        for (int length : lengths) {
                            if (from + length > answer.length()) {
                                break;
                            }
                            String part = answer.substring(from, from + length);
                            if (words.contains(part)) {
                                found.add(part);
                            }
                        }
                    }
                }
            }
        }
        int written = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            for (String line : lines) {
                if (found.contains(word(line))) {
                    writer.write(line);
                    writer.write('\n');
                    written++;
                }
            }
        }
        return written;
    }

    /**
     * Returns the word of a line of the table.
     *
     * @param line a line of the table
     * @return the second column, or an empty string for a comment ({@code #} at the head) and for a line without a
     *         second column
     */
    private static String word(String line) {
        if (line.startsWith("#")) {
            return "";
        }
        String[] cols = line.split("\t");
        return cols.length < 2 ? "" : cols[1];
    }
}
