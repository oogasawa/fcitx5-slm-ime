package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Counts, from {@code 600-sentences.tsv}, the rates of correct bunsetsu and sentences of every table, and how the
 * bunsetsu change from one table to the next. It can be run again after a person has corrected the verdicts.
 */
public final class Score {

    private static final List<String> PROCESSES = List.of("mechanical", "jmdict", "kanjidic2", "sudachi");

    private Score() {
    }

    /** Prints the counts, and writes the bunsetsu that changed to {@code changes}. */
    public static void print(Path judged, Path changes) throws IOException {
        List<String> lines = Files.readAllLines(judged, StandardCharsets.UTF_8);
        Map<String, List<String[]>> groups = new LinkedHashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] c = line.split("\t", -1);
            groups.computeIfAbsent(c[0] + "\t" + c[5], k -> new ArrayList<>()).add(c);
        }
        System.out.println("benchmark\tmodel\ttable\tbunsetsu\tcorrect\t%\tsentences\tall correct\t%");
        groups.forEach((group, rows) -> {
            for (int stage = 0; stage < 5; stage++) {
                int correct = 0;
                Map<String, Boolean> sentences = new LinkedHashMap<>();
                for (String[] c : rows) {
                    boolean right = c[11 + stage].equals("1");
                    correct += right ? 1 : 0;
                    sentences.merge(c[1], right, Boolean::logicalAnd);
                }
                long all = sentences.values().stream().filter(v -> v).count();
                System.out.printf(Locale.ROOT, "%s\t%d\t%d\t%d\t%.2f\t%d\t%d\t%.2f%n", group, stage + 1, rows.size(),
                        correct, 100.0 * correct / rows.size(), sentences.size(), all,
                        100.0 * all / sentences.size());
            }
        });
        System.out.println();
        System.out.println("benchmark\tmodel\tprocess\tstays correct\twrong to correct\tcorrect to wrong\tstays wrong");
        List<String> changed = new ArrayList<>(List.of("process\tchange\tbenchmark\tsentence\tbunsetsu\tmodel\ttext"
                + "\tbefore\tafter\tfull text"));
        int[][] total = new int[4][4];
        groups.forEach((group, rows) -> {
            for (int p = 0; p < 4; p++) {
                int[] n = new int[4];
                for (String[] c : rows) {
                    boolean before = c[11 + p].equals("1");
                    boolean after = c[12 + p].equals("1");
                    int kind = before ? (after ? 0 : 2) : (after ? 1 : 3);
                    n[kind]++;
                    total[p][kind]++;
                    if (before != after) {
                        changed.add(PROCESSES.get(p) + "\t" + (after ? "wrong to correct" : "correct to wrong") + "\t"
                                + c[0] + "\t" + c[1] + "\t" + c[2] + "\t" + c[5] + "\t" + c[4] + "\t" + c[6 + p] + "\t"
                                + c[7 + p] + "\t" + c[3]);
                    }
                }
                System.out.println(group + "\t" + PROCESSES.get(p) + "\t" + n[0] + "\t" + n[1] + "\t" + n[2] + "\t"
                        + n[3]);
            }
        });
        for (int p = 0; p < 4; p++) {
            System.out.println("all\tboth\t" + PROCESSES.get(p) + "\t" + total[p][0] + "\t" + total[p][1] + "\t"
                    + total[p][2] + "\t" + total[p][3]);
        }
        Files.write(changes, changed, StandardCharsets.UTF_8);
    }
}
