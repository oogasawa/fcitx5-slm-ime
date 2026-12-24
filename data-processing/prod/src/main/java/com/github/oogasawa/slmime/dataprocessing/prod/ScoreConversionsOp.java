package com.github.oogasawa.slmime.dataprocessing.prod;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength.PyText;
import com.github.oogasawa.slmime.dataprocessing.prod.comparesystems.Py;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Scores the output of one system on the rows of a benchmark and writes the metrics table.
 *
 * <p>Arguments: {@code --system NAME --benchmark NAME --reference SELECTED.tsv (--answers ANSWERS.jsonl |
 * --hypotheses HYP.tsv) --output METRICS.tsv [--no-boundary] [--times FILE] [--hypotheses-out FILE]
 * [--places-out FILE]}. {@code --times} gives one time in milliseconds per line, for a hypotheses file.
 * The reference is the {@code source TAB target} file written by {@code engine-requests} (or a plain
 * {@code reading TAB target} file).
 * The answers are the lines of {@code conversion-dump} in the order of the requests; the output of a row is the
 * first candidate of every segment joined with {@code |}. A hypotheses file has {@code source TAB output} lines
 * (the dump of {@code greedy_check.py}) or the four columns {@code kana ref hyp cer} that {@code compare-systems}
 * writes; its rows are in the order of the reference. {@code --no-boundary} leaves the boundary column empty (for
 * systems that write no bunsetsu marks). {@code --places-out} writes, for every row, the strict and the loose
 * number of places to correct ({@code strict TAB loose}), for checking against {@code score_variants.py}.
 *
 * <h2>The table</h2>
 * One line is written for every pair of a scoring and a band: the scorings are {@code strict} and {@code loose},
 * the bands are {@code all} and the five bands of reading length of {@link ReadingBands}. A sentence is one row of
 * the benchmark: its reading (the input), its reference (the correct conversion, bunsetsu marks {@code |} between
 * the bunsetsu) and the output of the system. "Without marks" means the text with every {@code |} removed.
 * The columns are:
 * <ul>
 * <li>{@code system}, {@code benchmark}: the names given by {@code --system} and {@code --benchmark}.</li>
 * <li>{@code scoring}: {@code strict} counts every difference of characters ("P0" of the FineWeb-2 comparison).
 *     {@code loose} does not count a difference of notation only ("P3", see {@link LooseScoring}); on {@code loose}
 *     lines {@code conversion_cer_percent} and {@code boundary_cer_percent} are empty, because the loose scoring
 *     counts places, not characters.</li>
 * <li>{@code rows}: the number of sentences of the line (a row with an empty reading or an empty target is left
 *     out for every system). {@code chars}: the sum, over these sentences, of the number of code points of the
 *     reference without marks.</li>
 * <li>{@code conversion_cer_percent}: 100 times the sum of the edit distances (Levenshtein, one insertion,
 *     deletion or substitution of a code point costs 1) between the output and the reference, both without marks,
 *     divided by {@code chars}. It is pooled over the sentences, not the mean of per-sentence rates.</li>
 * <li>{@code exact_match_percent}: 100 times the number of sentences whose output without marks equals the
 *     reference without marks, divided by {@code rows}.</li>
 * <li>{@code boundary_cer_percent}: the bunsetsu boundaries only. Every character of the output and of the
 *     reference is replaced by one symbol and {@code |} stays; 100 times the sum of the edit distances between
 *     these two strings, divided by the sum of the code points of the reference with marks. It is empty for Mozc
 *     and Anthy (they write no bunsetsu marks, {@code --no-boundary}).</li>
 * <li>{@code ms_per_row}: the mean time in milliseconds for one sentence. For the engine it is the {@code ms} that
 *     {@code conversion-dump} reports (measured while several processes run at the same time). For Mozc and Anthy
 *     it is the wall-clock time of the conversion call of one sentence ({@code compare-systems mozc|anthy
 *     --ms-out}, read with {@code --times}; for Mozc it includes the session reset). It is empty when no times
 *     are given.</li>
 * <li>{@code band}: {@code all}, or the reading length in code points of the hiragana reading: {@code 20-29},
 *     {@code 30-39}, {@code 40-49}, {@code 50-59}, {@code 60+}. A reading under 20 code points belongs to no
 *     band; it is counted only in {@code all}.</li>
 * <li>{@code errors_per_sentence}: the mean number of places to correct: the number of opcodes other than
 *     {@code equal} of {@code PySequenceMatcher.ofStrings(reference, output, false)} (Python {@code difflib}),
 *     that is the runs of differing characters, with the marks removed from both; under {@code loose} the places
 *     of a tolerated notation difference are not counted.</li>
 * <li>{@code clean_share_percent}: 100 times the share of sentences with no place to correct. Under {@code strict}
 *     it equals {@code exact_match_percent}; under {@code loose} it is the share of sentences that are correct
 *     except for notation, and {@code exact_match_percent} on a loose line has the same value.</li>
 * </ul>
 * The rates are rounded half to even to 2 decimals ({@code errors_per_sentence} and the CERs) or 1 decimal (the
 * shares). The rows are chosen by {@link EngineRequestsOp}: every row, evenly spaced rows ({@code sampleN}), or up
 * to N rows per band ({@code bandN}); the table does not say which, the file name does.
 */
public final class ScoreConversionsOp implements Operation {
    /** The header of the metrics table; the columns are described in the class comment. */
    public static final String HEADER = "system\tbenchmark\tscoring\trows\tchars\tconversion_cer_percent\texact_match_percent"
            + "\tboundary_cer_percent\tms_per_row\tband\terrors_per_sentence\tclean_share_percent";

    /** The logger of this operation. */
    private static final Logger LOG = Logger.getLogger(ScoreConversionsOp.class.getName());

    /** Creates the operation; it keeps no state. */
    public ScoreConversionsOp() {
    }

    /**
     * Appends the line for all rows and one line for each band of reading length.
     *
     * @param sb        receives the lines, each ended by a newline
     * @param system    the value of the {@code system} column
     * @param benchmark the value of the {@code benchmark} column
     * @param scoring   {@code strict} or {@code loose}
     * @param rows      the scored rows
     * @param boundary  whether the boundary error rate is written
     */
    private static void appendGroups(StringBuilder sb, String system, String benchmark, String scoring,
            List<Row> rows, boolean boundary) {
        List<List<Row>> groups = new ArrayList<>();
        groups.add(rows);
        for (int b = 0; b < ReadingBands.count(); b++) {
            groups.add(new ArrayList<>());
        }
        for (Row row : rows) {
            int band = ReadingBands.bandOf(row.reading().codePointCount(0, row.reading().length()));
            if (band >= 0) {
                groups.get(band + 1).add(row);
            }
        }
        for (int g = 0; g < groups.size(); g++) {
            String band = g == 0 ? "all" : ReadingBands.label(g - 1);
            sb.append(line(system, benchmark, scoring, band, groups.get(g), boundary)).append('\n');
        }
    }

    /**
     * Makes one line of the table from the rows of one group. A rate whose denominator is 0 is left empty; the time
     * column is empty when the first row has no time.
     *
     * @param system    the value of the {@code system} column
     * @param benchmark the value of the {@code benchmark} column
     * @param scoring   {@code strict} or {@code loose}
     * @param band      the value of the {@code band} column
     * @param rows      the rows of the group
     * @param boundary  whether the boundary error rate is written
     * @return the line, without a newline
     */
    private static String line(String system, String benchmark, String scoring, String band, List<Row> rows,
            boolean boundary) {
        boolean loose = scoring.equals("loose");
        long chars = 0;
        long errors = 0;
        long exact = 0;
        long boundaryChars = 0;
        long boundaryErrors = 0;
        long places = 0;
        long clean = 0;
        double ms = 0;
        for (Row row : rows) {
            String plainTarget = row.target().replace("|", "");
            String plainOutput = row.output().replace("|", "");
            errors += Py.editDistance(plainOutput, plainTarget);
            chars += plainTarget.codePointCount(0, plainTarget.length());
            boundaryErrors += Py.editDistance(marks(row.output()), marks(row.target()));
            boundaryChars += row.target().codePointCount(0, row.target().length());
            int n = loose ? LooseScoring.places(plainTarget, plainOutput)
                    : ReadingBands.places(plainTarget, plainOutput);
            places += n;
            clean += n == 0 ? 1 : 0;
            exact += (loose ? n == 0 : plainOutput.equals(plainTarget)) ? 1 : 0;
            ms += Math.max(row.ms(), 0);
        }
        boolean timed = !rows.isEmpty() && rows.get(0).ms() >= 0;
        String conversion = loose || chars == 0 ? "" : ReadingBands.fixed((double) errors / chars * 100, 2);
        String exactMatch = rows.isEmpty() ? "" : ReadingBands.fixed((double) exact / rows.size() * 100, 1);
        String boundaryCer = loose || !boundary || boundaryChars == 0 ? ""
                : ReadingBands.fixed((double) boundaryErrors / boundaryChars * 100, 2);
        String perRow = !timed ? "" : ReadingBands.fixed(ms / rows.size(), 2);
        String perSentence = rows.isEmpty() ? "" : ReadingBands.fixed((double) places / rows.size(), 2);
        String cleanShare = rows.isEmpty() ? "" : ReadingBands.fixed((double) clean / rows.size() * 100, 1);
        return String.join("\t", system, benchmark, scoring, String.valueOf(rows.size()), String.valueOf(chars), conversion,
                exactMatch, boundaryCer, perRow, band, perSentence, cleanShare);
    }

    /**
     * Returns a text with every character but {@code |} replaced by one symbol ({@code marks()} of
     * {@code greedy_check.py}), so that only the bunsetsu boundaries are compared.
     *
     * @param text the text with bunsetsu marks
     * @return the masked text
     */
    static String marks(String text) {
        StringBuilder sb = new StringBuilder();
        text.codePoints().forEach(c -> sb.append(c == '|' ? '|' : '.'));
        return sb.toString();
    }

    @Override
    public String name() {
        return "score-conversions";
    }

    /**
     * Reads the output and the time of every answer line of {@code conversion-dump}; empty lines are skipped. The
     * output is the first candidate of every segment joined with {@code |}; a missing time is 0.
     *
     * @param path    the answer file
     * @param outputs receives the outputs
     * @param times   receives the times in milliseconds
     * @throws IOException           when the file cannot be read or a line is not JSON
     * @throws IllegalStateException when an answer has no segments
     */
    private static void readAnswers(Path path, List<String> outputs, List<Double> times) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (line.isEmpty()) {
                continue;
            }
            JsonNode root = mapper.readTree(line);
            JsonNode segments = root.path("answer").path("segments");
            if (!segments.isArray()) {
                throw new IllegalStateException("answer without segments: " + line);
            }
            List<String> parts = new ArrayList<>();
            for (JsonNode segment : segments) {
                parts.add(segment.path("candidates").path(0).asText(""));
            }
            outputs.add(String.join("|", parts));
            times.add(root.path("ms").asDouble());
        }
    }

    /**
     * Reads the outputs of a hypotheses file and checks each row against the reference row of the same number.
     *
     * @param path    the hypotheses file, in one of the two forms of the class comment
     * @param refs    the reference rows
     * @param outputs receives the outputs
     * @throws IOException           when the file cannot be read
     * @throws IllegalStateException when a row differs from the reference, has a wrong number of columns, or there are
     *                               more rows than in the reference
     */
    private static void readHypotheses(Path path, List<String[]> refs, List<String> outputs) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String raw : PyText.readLines(path)) {
            lines.add(PyText.rstripNewline(raw));
        }
        if (!lines.isEmpty() && lines.get(0).startsWith("kana\tref\thyp\t")) {
            lines.remove(0);
        }
        for (int i = 0; i < lines.size(); i++) {
            String[] cols = PyText.split(lines.get(i), '\t');
            if (i >= refs.size()) {
                throw new IllegalStateException("more hypotheses than reference rows");
            }
            String key = EngineRequestsOp.reading(refs.get(i)[0]);
            if (cols.length >= 4) {
                // compare-systems strips the white space around the kana
                if (!cols[0].equals(Py.strip(key))) {
                    throw new IllegalStateException("row " + (i + 1) + ": reading differs from the reference");
                }
                outputs.add(cols[2]);
            } else if (cols.length == 2) {
                if (!cols[0].equals(refs.get(i)[0])) {
                    throw new IllegalStateException("row " + (i + 1) + ": source differs from the reference");
                }
                outputs.add(cols[1]);
            } else {
                throw new IllegalStateException("row " + (i + 1) + ": expected 2 or 4 columns");
            }
        }
    }

    /**
     * Reads the rows of the reference; lines without a tab are skipped.
     *
     * @param path the reference file
     * @return the rows as {@code {source, target}}
     * @throws IOException when the file cannot be read
     */
    private static List<String[]> readReference(Path path) throws IOException {
        List<String[]> rows = new ArrayList<>();
        for (String raw : PyText.readLines(path)) {
            String line = PyText.rstripNewline(raw);
            int tab = line.indexOf('\t');
            if (tab >= 0) {
                rows.add(new String[] {line.substring(0, tab), line.substring(tab + 1)});
            }
        }
        return rows;
    }

    /**
     * Scores the output of one system and writes the metrics table, and on request the outputs and the places per row.
     *
     * @param args see {@link #usage()}
     * @return 0
     * @throws IllegalArgumentException when the arguments are wrong or both or neither of {@code --answers} and
     *                                  {@code --hypotheses} are given
     * @throws IllegalStateException    when the files do not have matching rows
     * @throws Exception                when a file cannot be read or written
     */
    @Override
    public int run(String[] args) throws Exception {
        String system = null;
        String benchmark = null;
        Path reference = null;
        Path answers = null;
        Path hypotheses = null;
        Path output = null;
        Path hypothesesOut = null;
        Path placesOut = null;
        Path timesFile = null;
        boolean boundary = true;
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals("--no-boundary")) {
                boundary = false;
            } else if (i + 1 >= args.length) {
                throw new IllegalArgumentException("missing value for " + args[i]);
            } else if (args[i].equals("--system")) {
                system = args[++i];
            } else if (args[i].equals("--benchmark")) {
                benchmark = args[++i];
            } else if (args[i].equals("--reference")) {
                reference = Path.of(args[++i]);
            } else if (args[i].equals("--answers")) {
                answers = Path.of(args[++i]);
            } else if (args[i].equals("--hypotheses")) {
                hypotheses = Path.of(args[++i]);
            } else if (args[i].equals("--times")) {
                timesFile = Path.of(args[++i]);
            } else if (args[i].equals("--places-out")) {
                placesOut = Path.of(args[++i]);
            } else if (args[i].equals("--output")) {
                output = Path.of(args[++i]);
            } else if (args[i].equals("--hypotheses-out")) {
                hypothesesOut = Path.of(args[++i]);
            } else {
                throw new IllegalArgumentException("unrecognized argument: " + args[i]);
            }
        }
        if (system == null || benchmark == null || reference == null || output == null
                || (answers == null) == (hypotheses == null)) {
            throw new IllegalArgumentException("usage: " + usage());
        }
        List<String[]> allRefs = readReference(reference);
        // A row with an empty reading or an empty target has nothing to convert or to score; it is left out for every
        // system (compare-systems skips it as well), so that all systems are scored on the same rows
        boolean[] keep = new boolean[allRefs.size()];
        List<String[]> refs = new ArrayList<>();
        for (int i = 0; i < keep.length; i++) {
            String[] ref = allRefs.get(i);
            keep[i] = !Py.strip(EngineRequestsOp.reading(ref[0])).isEmpty() && !Py.strip(ref[1]).isEmpty();
            if (keep[i]) {
                refs.add(ref);
            }
        }
        List<String> outputs = new ArrayList<>();
        List<Double> times = new ArrayList<>();
        if (answers != null) {
            List<String> allOutputs = new ArrayList<>();
            List<Double> allTimes = new ArrayList<>();
            readAnswers(answers, allOutputs, allTimes);
            if (allOutputs.size() != allRefs.size()) {
                throw new IllegalStateException("the reference has " + allRefs.size() + " rows but the output has "
                        + allOutputs.size());
            }
            for (int i = 0; i < keep.length; i++) {
                if (keep[i]) {
                    outputs.add(allOutputs.get(i));
                    times.add(allTimes.get(i));
                }
            }
        } else {
            readHypotheses(hypotheses, refs, outputs);
            if (timesFile != null) {
                for (String line : Files.readAllLines(timesFile, StandardCharsets.UTF_8)) {
                    times.add(Double.parseDouble(line.strip()));
                }
                if (times.size() != refs.size()) {
                    throw new IllegalStateException("the reference has " + refs.size() + " rows but --times has "
                            + times.size());
                }
            }
        }
        if (outputs.size() != refs.size()) {
            throw new IllegalStateException("the reference has " + refs.size() + " rows but the output has "
                    + outputs.size());
        }
        List<Row> rows = new ArrayList<>();
        StringBuilder dump = new StringBuilder();
        for (int i = 0; i < refs.size(); i++) {
            String[] ref = refs.get(i);
            rows.add(new Row(EngineRequestsOp.reading(ref[0]), ref[1], outputs.get(i),
                    times.isEmpty() ? -1 : times.get(i)));
            dump.append(ref[0]).append('\t').append(outputs.get(i)).append('\n');
        }
        if (hypothesesOut != null) {
            Files.writeString(hypothesesOut, dump, StandardCharsets.UTF_8);
        }
        if (placesOut != null) {
            StringBuilder places = new StringBuilder();
            for (Row row : rows) {
                String target = row.target().replace("|", "");
                String out = row.output().replace("|", "");
                places.append(ReadingBands.places(target, out)).append('\t').append(LooseScoring.places(target, out))
                        .append('\n');
            }
            Files.writeString(placesOut, places, StandardCharsets.UTF_8);
        }
        Files.writeString(output, table(system, benchmark, rows, boundary), StandardCharsets.UTF_8);
        LOG.info("scored " + rows.size() + " rows of " + system + " on " + benchmark);
        return 0;
    }

    /**
     * Makes the metrics table: the header, then for each scoring the line for all rows and a line for each band.
     *
     * @param system    the value of the {@code system} column
     * @param benchmark the value of the {@code benchmark} column
     * @param rows      the scored rows
     * @param boundary  whether the boundary error rate is written
     * @return the table, each line ended by a newline
     */
    static String table(String system, String benchmark, List<Row> rows, boolean boundary) {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
        for (String scoring : new String[] {"strict", "loose"}) {
            appendGroups(sb, system, benchmark, scoring, rows, boundary);
        }
        return sb.toString();
    }

    @Override
    public String usage() {
        return "--system NAME --benchmark NAME --reference SELECTED.tsv (--answers A.jsonl | --hypotheses H.tsv)"
                + " --output METRICS.tsv [--no-boundary] [--times FILE] [--hypotheses-out FILE] [--places-out FILE]"
                + "  writes the metrics table";
    }

    /**
     * One scored sentence.
     *
     * @param reading the hiragana reading
     * @param target  the correct conversion with bunsetsu marks
     * @param output  the output of the system with bunsetsu marks, when it writes them
     * @param ms      the conversion time in milliseconds; negative when it is not known
     */
    record Row(String reading, String target, String output, double ms) {}
}
