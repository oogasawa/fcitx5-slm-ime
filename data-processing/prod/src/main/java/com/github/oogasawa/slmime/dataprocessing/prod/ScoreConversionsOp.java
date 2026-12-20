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
 * Scores the output of one system on the rows of a benchmark and writes the metrics table: one line for all rows
 * ({@code band} = {@code all}) and one for each band of reading length (the bands of {@code accuracy-by-length}).
 *
 * <p>Arguments: {@code --system NAME --benchmark NAME --reference SELECTED.tsv (--answers ANSWERS.jsonl |
 * --hypotheses HYP.tsv) --output METRICS.tsv [--no-boundary] [--hypotheses-out FILE]}. The reference is the
 * {@code source TAB target} file written by {@code engine-requests} (or a plain {@code reading TAB target} file).
 * The answers are the lines of {@code conversion-dump} in the order of the requests; the output of a row is the
 * first candidate of every segment joined with {@code |}. A hypotheses file has {@code source TAB output} lines
 * (the dump of {@code greedy_check.py}) or the four columns {@code kana ref hyp cer} that {@code compare-systems}
 * writes; its rows are in the order of the reference. {@code --no-boundary} leaves the boundary column empty (for
 * systems that write no bunsetsu marks).
 *
 * <p>The table has the columns {@code system benchmark rows chars conversion_cer_percent exact_match_percent
 * boundary_cer_percent ms_per_row band errors_per_sentence clean_share_percent}.
 */
public final class ScoreConversionsOp implements Operation {

    private static final Logger LOG = Logger.getLogger(ScoreConversionsOp.class.getName());

    /** The header of the metrics table. */
    public static final String HEADER = "system\tbenchmark\trows\tchars\tconversion_cer_percent\texact_match_percent"
            + "\tboundary_cer_percent\tms_per_row\tband\terrors_per_sentence\tclean_share_percent";

    /** One scored sentence. {@code ms} is negative when the time is not known. */
    record Row(String reading, String target, String output, double ms) {}

    @Override
    public String name() {
        return "score-conversions";
    }

    @Override
    public String usage() {
        return "--system NAME --benchmark NAME --reference SELECTED.tsv (--answers A.jsonl | --hypotheses H.tsv)"
                + " --output METRICS.tsv [--no-boundary] [--hypotheses-out FILE]  writes the metrics table";
    }

    @Override
    public int run(String[] args) throws Exception {
        String system = null;
        String benchmark = null;
        Path reference = null;
        Path answers = null;
        Path hypotheses = null;
        Path output = null;
        Path hypothesesOut = null;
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
        List<String[]> refs = readReference(reference);
        List<String> outputs = new ArrayList<>();
        List<Double> times = new ArrayList<>();
        if (answers != null) {
            readAnswers(answers, outputs, times);
        } else {
            readHypotheses(hypotheses, refs, outputs);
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
        Files.writeString(output, table(system, benchmark, rows, boundary), StandardCharsets.UTF_8);
        LOG.info("scored " + rows.size() + " rows of " + system + " on " + benchmark);
        return 0;
    }

    /** The metrics table: the header, the line for all rows, and a line for each band of reading length. */
    static String table(String system, String benchmark, List<Row> rows, boolean boundary) {
        StringBuilder sb = new StringBuilder(HEADER).append('\n');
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
            sb.append(line(system, benchmark, band, groups.get(g), boundary)).append('\n');
        }
        return sb.toString();
    }

    private static String line(String system, String benchmark, String band, List<Row> rows, boolean boundary) {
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
            exact += plainOutput.equals(plainTarget) ? 1 : 0;
            boundaryErrors += Py.editDistance(marks(row.output()), marks(row.target()));
            boundaryChars += row.target().codePointCount(0, row.target().length());
            int n = ReadingBands.places(plainTarget, plainOutput);
            places += n;
            clean += n == 0 ? 1 : 0;
            ms += Math.max(row.ms(), 0);
        }
        boolean timed = !rows.isEmpty() && rows.get(0).ms() >= 0;
        String conversion = chars == 0 ? "" : ReadingBands.fixed((double) errors / chars * 100, 2);
        String exactMatch = rows.isEmpty() ? "" : ReadingBands.fixed((double) exact / rows.size() * 100, 1);
        String boundaryCer = !boundary || boundaryChars == 0 ? ""
                : ReadingBands.fixed((double) boundaryErrors / boundaryChars * 100, 2);
        String perRow = !timed ? "" : ReadingBands.fixed(ms / rows.size(), 2);
        String perSentence = rows.isEmpty() ? "" : ReadingBands.fixed((double) places / rows.size(), 2);
        String cleanShare = rows.isEmpty() ? "" : ReadingBands.fixed((double) clean / rows.size() * 100, 1);
        return String.join("\t", system, benchmark, String.valueOf(rows.size()), String.valueOf(chars), conversion,
                exactMatch, boundaryCer, perRow, band, perSentence, cleanShare);
    }

    /** The text with every character but {@code |} replaced by one symbol (greedy_check.py: marks()). */
    static String marks(String text) {
        StringBuilder sb = new StringBuilder();
        text.codePoints().forEach(c -> sb.append(c == '|' ? '|' : '.'));
        return sb.toString();
    }

    /** The rows of the reference as {@code {source, target}}. */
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

    /** The output and the time of every answer line of {@code conversion-dump}. */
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

    /** The outputs of a hypotheses file, checked against the reference rows. */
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
                if (!cols[0].equals(key.strip())) {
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
}
