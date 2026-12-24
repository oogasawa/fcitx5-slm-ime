package com.github.oogasawa.slmime.dataprocessing.prod;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

/**
 * Chooses rows of pair files so that the share of rows in each band of reading length is the share in a reference
 * file. The reading length is the number of code points of the first column without the bunsetsu marks {@code |}.
 * The bands are under 20, 20-29, 30-39, 40-49, 50-59 and 60 or more.
 *
 * <p>Arguments: {@code REFERENCE.tsv INPUT_DIR OUT.tsv [--seed N] [--min-rows N]}. The reference and every
 * {@code *_pairs.tsv} of {@code INPUT_DIR} have one header line. The output has the header of the first input file
 * and the chosen rows unchanged, in the order of the file names and of the lines. The number of output rows is the
 * largest that every band of the input can give; when it is below {@code --min-rows}, nothing is written and the
 * exit status is 1; the same happens when every input file is empty.
 */
public final class SampleByLengthOp implements Operation {
    /**
     * The names of the six bands of reading length, in band index order.
     * Chosen by hand; no measurement is recorded.
     */
    static final String[] BAND_NAMES = {"<20", "20-29", "30-39", "40-49", "50-59", "60+"};

    /** Creates the operation; it keeps no state. */
    public SampleByLengthOp() {
    }

    /**
     * Returns the band of a row, from its reading (the first column, or the whole line when there is no tab) without
     * the bunsetsu marks, counted in code points.
     *
     * @param line a row of a pair file
     * @return the index into {@link #BAND_NAMES}
     */
    static int band(String line) {
        int tab = line.indexOf('\t');
        String reading = (tab < 0 ? line : line.substring(0, tab)).replace("|", "");
        int length = reading.codePointCount(0, reading.length());
        if (length < 20) {
            return 0;
        }
        if (length >= 60) {
            return 5;
        }
        return length / 10 - 1;
    }

    @Override
    public String name() {
        return "sample-by-length";
    }

    /**
     * Runs the operation, printing the report to standard output.
     *
     * @param args see {@link #usage()}
     * @return 0 when the file was written, 1 when nothing was written
     * @throws IOException when a file cannot be read or written
     */
    @Override
    public int run(String[] args) throws IOException {
        PrintStream out = new PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8");
        return run(args, out);
    }

    /**
     * Chooses the rows and writes the output file. The shuffle of each band uses one {@link Random} seeded with
     * {@code --seed} (default 20261216), so the same input and seed give the same rows.
     * Chosen by hand; no measurement is recorded.
     * The default of {@code --min-rows} is 0.
     *
     * @param args   see {@link #usage()}
     * @param report receives the table of the shares per band and the final line
     * @return 0 when the file was written, 1 when fewer rows than {@code --min-rows} could be chosen or every input
     *         file is empty
     * @throws IOException              when a file cannot be read or written
     * @throws IllegalArgumentException when there are not three file arguments, the reference has no rows or the input
     *                                  directory has no {@code *_pairs.tsv}
     */
    public int run(String[] args, PrintStream report) throws IOException {
        List<String> positional = new ArrayList<>();
        long seed = 20261216L;
        long minRows = 0;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--seed" -> seed = Long.parseLong(args[++i]);
                case "--min-rows" -> minRows = Long.parseLong(args[++i]);
                default -> positional.add(args[i]);
            }
        }
        if (positional.size() != 3) {
            throw new IllegalArgumentException("usage: " + usage());
        }
        Path reference = Path.of(positional.get(0));
        Path inputDir = Path.of(positional.get(1));
        Path output = Path.of(positional.get(2));

        long[] referenceCount = new long[BAND_NAMES.length];
        List<String> referenceLines = Files.readAllLines(reference, StandardCharsets.UTF_8);
        if (referenceLines.size() < 2) {
            throw new IllegalArgumentException("the reference has no rows: " + reference);
        }
        for (String line : referenceLines.subList(1, referenceLines.size())) {
            referenceCount[band(line)]++;
        }
        long referenceTotal = referenceLines.size() - 1L;


        List<Path> files;
        try (Stream<Path> s = Files.list(inputDir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith("_pairs.tsv")).sorted().toList();
        }
        if (files.isEmpty()) {
            throw new IllegalArgumentException("no *_pairs.tsv in " + inputDir);
        }
        String header = null;
        List<String> rows = new ArrayList<>();
        for (Path f : files) {
            List<String> lines = Files.readAllLines(f, StandardCharsets.UTF_8);
            if (lines.isEmpty()) {
                continue;   // a file without even a header has no rows
            }
            if (header == null) {
                header = lines.get(0);
            }
            rows.addAll(lines.subList(1, lines.size()));
        }
        if (header == null) {
            // every file is empty: there is no header to write, and no row to choose
            report.println("every *_pairs.tsv in " + inputDir + " is empty; nothing written");
            return 1;
        }
        List<List<Integer>> byBand = new ArrayList<>();
        for (int b = 0; b < BAND_NAMES.length; b++) {
            byBand.add(new ArrayList<>());
        }
        for (int i = 0; i < rows.size(); i++) {
            byBand.get(band(rows.get(i))).add(i);
        }

        // The largest total N such that every band can give floor(N * share) rows.
        long total = Long.MAX_VALUE;
        for (int b = 0; b < BAND_NAMES.length; b++) {
            if (referenceCount[b] > 0) {
                total = Math.min(total, byBand.get(b).size() * referenceTotal / referenceCount[b]);
            }
        }
        long[] chosenCount = new long[BAND_NAMES.length];
        long chosenTotal = 0;
        for (int b = 0; b < BAND_NAMES.length; b++) {
            chosenCount[b] = total * referenceCount[b] / referenceTotal;
            chosenTotal += chosenCount[b];
        }

        report.println("band\treference_rows\treference_share\tinput_rows\tchosen_rows\tchosen_share");
        for (int b = 0; b < BAND_NAMES.length; b++) {
            report.printf("%s\t%d\t%.2f%%\t%d\t%d\t%.2f%%%n", BAND_NAMES[b], referenceCount[b],
                    100.0 * referenceCount[b] / referenceTotal, byBand.get(b).size(), chosenCount[b],
                    chosenTotal == 0 ? 0.0 : 100.0 * chosenCount[b] / chosenTotal);
        }
        report.printf("total\t%d\t100.00%%\t%d\t%d\t100.00%%%n", referenceTotal, rows.size(), chosenTotal);
        if (chosenTotal < minRows) {
            report.println("chosen rows " + chosenTotal + " < --min-rows " + minRows + "; nothing written");
            return 1;
        }

        Random random = new Random(seed);
        List<Integer> chosen = new ArrayList<>();
        for (int b = 0; b < BAND_NAMES.length; b++) {
            List<Integer> indices = new ArrayList<>(byBand.get(b));
            Collections.shuffle(indices, random);
            chosen.addAll(indices.subList(0, (int) chosenCount[b]));
        }
        Collections.sort(chosen);
        List<String> outLines = new ArrayList<>(chosen.size() + 1);
        outLines.add(header);
        for (int i : chosen) {
            outLines.add(rows.get(i));
        }
        Files.write(output, outLines, StandardCharsets.UTF_8);
        report.println("wrote " + chosen.size() + " rows to " + output + " (seed " + seed + ")");
        return 0;
    }

    @Override
    public String usage() {
        return "REFERENCE.tsv INPUT_DIR OUT.tsv [--seed N] [--min-rows N]  chooses rows of INPUT_DIR/*_pairs.tsv"
                + " with the reference's share of rows per band of reading length";
    }
}
