package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.github.oogasawa.slmime.dataprocessing.prod.PyRandom;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Java version of {@code fineweb/select_pages.py}: selects whole pages of the new FineWeb-2 chunks so that every band
 * of the length of the reading is expected to have TARGET rows. Writes {@code select_P.json} and
 * {@code select_pages.tsv} to the output directory and the summary to the given stream.
 *
 * <p>It is run from the command line of the {@code select-pages} tool, on one thread; an instance is used once.
 */
public final class SelectPages {
    /**
     * The bands of the length of the reading: {lowest, highest} in characters, 20 to 29, 30 to 39, 40 to 49, 50 to 59,
     * and 60 or more. The tables of the evaluation are compared band by band, so every band needs about the same
     * number of rows. A reading shorter than 20 characters is in no band.
     */
    private static final int[][] BANDS = {{20, 29}, {30, 39}, {40, 49}, {50, 59}, {60, Integer.MAX_VALUE}};

    /** The old pairs. */
    private final Path simPairsDir;
    /** The chunks of the new sample. */
    private final Path newChunksDir;
    /** The pair directories whose sentences are already in the training data. */
    private final List<Path> trainDirs;
    /** The output directory. */
    private final Path outDir;
    /** The stream of the summary lines. */
    private final PrintStream out;

    /**
     * Creates a selection over the given directories; nothing is read until {@link #run}.
     *
     * @param simPairsDir  the old pairs ({@code sim/pairs} in Python)
     * @param newChunksDir the chunks of the new sample ({@code newfw})
     * @param trainDirs    the pair directories of units 1 and 2 ({@code run_u1/pairs}, {@code run_u12/clean2})
     * @param outDir       where {@code select_P.json} and {@code select_pages.tsv} are written; it must exist
     * @param out          the stream that receives the summary lines
     */
    public SelectPages(Path simPairsDir, Path newChunksDir, List<Path> trainDirs, Path outDir, PrintStream out) {
        this.simPairsDir = simPairsDir;
        this.newChunksDir = newChunksDir;
        this.trainDirs = trainDirs;
        this.outDir = outDir;
        this.out = out;
    }

    /**
     * Finds the band of a length of the reading.
     *
     * @param n the length of the reading in characters
     * @return the index into {@link #BANDS} of the band that holds {@code n}; null if {@code n} is below 20
     */
    private static Integer band(int n) {
        for (int i = 0; i < BANDS.length; i++) {
            if (BANDS[i][0] <= n && n <= BANDS[i][1]) {
                return i;
            }
        }
        return null;
    }

    /**
     * Finds the bucket of the length of the kanji text: steps of 5 characters, the last bucket (20) holding 100
     * characters or more. The step and the number of buckets are chosen by hand; no measurement is recorded.
     *
     * @param n the length of the kanji text in characters
     * @return the bucket, from 0 to 20
     */
    private static int bucket(int n) {
        return Math.min(n / 5, 20);
    }

    /**
     * Lists files like {@code sorted(glob.glob(dir/prefix*suffix))}: the names are sorted by code point.
     *
     * @param dir    the directory; if it is not a directory the result is empty
     * @param prefix the start of the file name
     * @param suffix the end of the file name; a name must be at least as long as both together
     * @return the files of {@code dir} that match, sorted by name
     * @throws IOException if the directory cannot be listed
     */
    private static List<Path> glob(Path dir, String prefix, String suffix) throws IOException {
        List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return files;
        }
        try (Stream<Path> s = Files.list(dir)) {
            s.forEach(p -> {
                String name = p.getFileName().toString();
                if (name.length() >= prefix.length() + suffix.length() && name.startsWith(prefix)
                        && name.endsWith(suffix)) {
                    files.add(p);
                }
            });
        }
        files.sort((a, b) -> PyText.compare(a.getFileName().toString(), b.getFileName().toString()));
        return files;
    }

    /**
     * Selects the pages and writes the two output files.
     *
     * @param target the number of rows each band is expected to have
     * @throws IOException if the directory of the old pairs does not exist, an input file is empty or malformed, or an
     *                     output file cannot be written
     */
    public void run(int target) throws IOException {
        // 1. P[bucket][band] from the old pairs
        if (!Files.isDirectory(simPairsDir)) {
            throw new IOException("the directory of the old pairs does not exist: " + simPairsDir);
        }
        Map<Integer, Integer> cnt = new LinkedHashMap<>();
        Map<Integer, int[]> hit = new LinkedHashMap<>();
        for (Path f : glob(simPairsDir, "fw_", "_pairs.tsv")) {
            String name = f.getFileName().toString();
            int idx = 0;
            for (String line : PyText.readLines(f)) {
                String[] row = RowsOf.parse(line);
                if (row == null) {
                    continue;
                }
                int index = idx++;
                if (row[3] != null) {
                    continue;   // skip
                }
                String[] r = PyText.split(row[0], "|").toArray(new String[0]);
                String[] k = PyText.split(row[1], "|").toArray(new String[0]);
                int[] cut = CutOf.cutOf(name, index, r, k);
                // len(to_hiragana(...)) is the number of code points of the join: the mapping keeps the length
                String joined = String.join("", Arrays.asList(r).subList(Math.min(cut[0], r.length), Math.min(cut[1], r.length)));
                int rl = PyText.len(joined);
                int b = bucket(PyText.len(row[1].replace("|", "")));
                cnt.merge(b, 1, Integer::sum);
                Integer i = band(rl);
                if (i != null) {
                    hit.computeIfAbsent(b, x -> new int[5])[i]++;
                }
            }
        }
        Map<Integer, double[]> p = new LinkedHashMap<>();
        for (Map.Entry<Integer, Integer> e : cnt.entrySet()) {
            int b = e.getKey();
            int[] h = hit.computeIfAbsent(b, x -> new int[5]);
            double[] v = new double[5];
            for (int i = 0; i < 5; i++) {
                v[i] = (double) h[i] / (double) e.getValue();
            }
            p.put(b, v);
        }
        StringBuilder json = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<Integer, double[]> e : p.entrySet()) {
            if (!first) {
                json.append(", ");
            }
            first = false;
            json.append('"').append(e.getKey()).append("\": [");
            double[] v = e.getValue();
            for (int i = 0; i < 5; i++) {
                if (i > 0) {
                    json.append(", ");
                }
                json.append(PyText.repr(v[i]));
            }
            json.append(']');
        }
        json.append('}');
        Files.write(outDir.resolve("select_P.json"), json.toString().getBytes(StandardCharsets.UTF_8));

        // 2. the pages of the new chunks
        Set<Long> train = new HashSet<>();
        for (Path d : trainDirs) {
            try (Stream<Path> s = Files.list(d)) {
                List<Path> fs = s.toList();   // the order does not matter: the result is a set
                for (Path f : fs) {
                    if (!f.getFileName().toString().endsWith("_pairs.tsv")) {
                        continue;
                    }
                    List<String> lines = PyText.readLines(f);
                    if (lines.isEmpty()) {
                        throw new IOException("empty file (StopIteration in Python): " + f);
                    }
                    for (String line : lines.subList(1, lines.size())) {
                        List<String> cols = PyText.split(line, "\t");
                        if (cols.size() > 1) {
                            train.add(PyText.hash8(cols.get(1).replace("|", "")));
                        }
                    }
                }
            }
        }
        List<Page> pages = new ArrayList<>();
        int dropped = 0;
        for (Path f : glob(newChunksDir, "fw_", ".tsv")) {
            Map<String, List<String>> cur = new LinkedHashMap<>();
            List<String> lines = PyText.readLines(f);
            if (lines.isEmpty()) {
                throw new IOException("empty file (StopIteration in Python): " + f);
            }
            for (String line : lines.subList(1, lines.size())) {
                List<String> c = PyText.split(PyText.rstripNewlines(line), "\t");
                if (c.size() < 3) {
                    throw new IOException("fewer than 3 columns (IndexError in Python): " + f + ": " + line);
                }
                cur.computeIfAbsent(c.get(2), x -> new ArrayList<>()).add(c.get(1));
            }
            for (Map.Entry<String, List<String>> e : cur.entrySet()) {
                boolean seen = false;
                for (String s : e.getValue()) {
                    if (train.contains(PyText.hash8(s))) {
                        seen = true;
                        break;
                    }
                }
                if (seen) {
                    dropped++;
                    continue;
                }
                pages.add(new Page(f.getFileName().toString(), e.getKey(), e.getValue()));
            }
        }
        out.println("pages " + pages.size() + " dropped for text in u1/u2: " + dropped);
        new PyRandom(5).shuffle(pages);
        double[][] y = new double[pages.size()][];
        for (int i = 0; i < pages.size(); i++) {
            y[i] = yieldOf(p, pages.get(i).sentences());
        }
        double[] tot = new double[5];
        List<Integer> chosen = new ArrayList<>();
        List<Integer> order = new ArrayList<>();
        double[] key = new double[pages.size()];
        for (int i = 0; i < pages.size(); i++) {
            order.add(i);
            key[i] = -(y[i][4] + y[i][3] * 0.5) / pages.get(i).sentences().size();
        }
        // sorted() is stable; the keys are compared as floats (-0.0 equals 0.0)
        order.sort((a, b) -> key[a] < key[b] ? -1 : key[a] > key[b] ? 1 : 0);
        for (int i : order) {
            boolean all = true;
            for (double t : tot) {
                if (!(t >= target)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                break;
            }
            chosen.add(i);
            for (int b = 0; b < 5; b++) {
                tot[b] += y[i][b];
            }
        }
        long sentences = 0;
        for (int i : chosen) {
            sentences += pages.get(i).sentences().size();
        }
        out.println("chosen pages " + chosen.size() + " sentences " + sentences);
        StringBuilder rounded = new StringBuilder("[");
        for (int b = 0; b < 5; b++) {
            if (b > 0) {
                rounded.append(", ");
            }
            rounded.append((long) Math.rint(tot[b]));   // Python round() rounds half to even
        }
        out.println("expected rows per band " + rounded + "]");
        StringBuilder tsv = new StringBuilder("chunk\tpage\tsentences\n");
        List<Integer> sorted = new ArrayList<>(chosen);
        sorted.sort(null);
        for (int i : sorted) {
            Page pg = pages.get(i);
            tsv.append(pg.chunk()).append('\t').append(pg.page()).append('\t').append(pg.sentences().size())
                    .append('\n');
        }
        Files.write(outDir.resolve("select_pages.tsv"), PyText.encodeUtf8(tsv.toString()));
    }

    /**
     * Computes the expected rows per band of a page: the sum over its sentences of the probabilities of their bucket.
     *
     * @param p  the probability of each band for each bucket, as made from the old pairs
     * @param ss the sentences of the page
     * @return the expected number of rows in each of the five bands; a sentence whose bucket is not in {@code p}
     *         adds nothing
     */
    private static double[] yieldOf(Map<Integer, double[]> p, List<String> ss) {
        double[] y = new double[5];
        for (String s : ss) {
            double[] v = p.get(bucket(PyText.len(s)));
            if (v != null) {
                for (int i = 0; i < 5; i++) {
                    y[i] += v[i];
                }
            }
        }
        return y;
    }

    /**
     * A page of a chunk.
     *
     * @param chunk     the file name of the chunk
     * @param page      the page number, as the text of the third column
     * @param sentences the sentences of the page, in the order of the chunk
     */
    private record Page(String chunk, String page, List<String> sentences) {
    }
}
