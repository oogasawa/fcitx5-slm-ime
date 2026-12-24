package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ports of compare_systems.py and compare_cut.py (the engines are passed in as converters). */
public final class Comparison {
    /** Matches a run of kana and kana punctuation. */
    static final Pattern KANA_RUN = Pattern.compile("[ぁ-ゖー、。・「」『』（）！？…゛゜]+");
    /** Separator between context and reading inside a with-context source. */
    static final String SEP_CHAR = "\u001f";

    private Comparison() {}

    /** Converts only the kana runs with the converter and keeps the other text as it is. */
    static String convertByRuns(String source, Converter convertKana) throws IOException {
        StringBuilder b = new StringBuilder();
        for (Run r : runs(source)) {
            b.append(r.kana() ? convertKana.convert(r.text()) : r.text());
        }
        return b.toString();
    }

    /** compare_cut.py main: args are with_context.tsv, the output file and the name=file specs. */
    public static int cut(String[] args, Converter mozc, Converter anthy, PrintStream out, PrintStream err)
            throws IOException {
        String testPath = args[0];
        String outPath = args[1];
        List<Hypotheses> models = new ArrayList<>();
        for (int i = 2; i < args.length; i++) {
            models.add(loadHypotheses(args[i]));
        }
        // two models of one name would share one output slot, and every row would be left out
        List<String> taken = new ArrayList<>(List.of("Mozc", "Anthy"));
        for (Hypotheses h : models) {
            if (taken.contains(h.name())) {
                throw new IllegalArgumentException("the model name is used twice: " + h.name());
            }
            taken.add(h.name());
        }

        record CutRow(String source, String context, String reading, String target) {}
        List<CutRow> rows = new ArrayList<>();
        for (String line : Py.readLines(testPath)) {
            String[] st = Py.split2(line, "\t");
            String[] cr = Py.split2(st[0], SEP_CHAR);
            rows.add(new CutRow(st[0], cr[0], cr[1], st[1].replace("|", "")));
        }

        List<String> names = new ArrayList<>();
        for (Hypotheses h : models) {
            names.add(h.name());
        }
        names.add("Mozc");
        names.add("Anthy");
        Map<String, List<Row>> results = new LinkedHashMap<>();
        for (String n : names) {
            results.put(n, new ArrayList<>());
        }
        List<String[]> detail = new ArrayList<>();
        int skipped = 0;
        int index = 0;
        for (CutRow r : rows) {
            index++;
            boolean pure = KANA_RUN.matcher(r.reading()).matches();
            Map<String, String> outputs = new HashMap<>();
            for (Hypotheses h : models) {
                String key = switch (h.kind()) {
                    case "source" -> r.source();
                    case "reading" -> r.reading();
                    default -> SEP_CHAR + r.reading();
                };
                if (h.table().containsKey(key)) {
                    outputs.put(h.name(), h.table().get(key));
                }
            }
            if (outputs.size() < models.size()) {
                skipped++;
                continue;
            }
            outputs.put("Mozc", convertByRuns(r.reading(), mozc));
            outputs.put("Anthy", convertByRuns(r.reading(), anthy));
            for (String name : names) {
                results.get(name).add(new Row(pure, r.target(), outputs.get(name)));
            }
            List<String> d = new ArrayList<>(List.of(r.context(), r.reading(), r.target()));
            for (String name : names) {
                d.add(outputs.get(name));
            }
            detail.add(d.toArray(new String[0]));
            progress(err, index, rows.size());
        }

        out.print((rows.size() - skipped) + " rows compared; " + skipped + " rows left out because a model gave no output "
                + "(its input was longer than the length the model was trained for)\n");
        for (boolean normalise : new boolean[] {false, true}) {
            out.print((normalise ? "symbols folded" : "raw text") + "\n");
            for (String name : names) {
                out.print("  " + summarise(name, results.get(name), normalise) + "\n");
            }
        }
        StringBuilder b = new StringBuilder("context\treading\treference");
        for (String name : names) {
            b.append('\t').append(name);
        }
        b.append('\n');
        for (String[] row : detail) {
            b.append(String.join("\t", row)).append('\n');
        }
        writeFile(outPath, b);
        return 0;
    }

    /** NFKC-normalises the text and folds the quote, comma, period and tilde variants to one form. */
    static String fold(String text) {
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder b = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            switch (c) {
                case '『' -> b.append('「');
                case '』' -> b.append('」');
                case '，', ',' -> b.append('、');
                case '．', '.' -> b.append('。');
                case '〜', '～' -> b.append('~');
                default -> b.append(c);
            }
        }
        return b.toString();
    }

    /** Loads {@code name=file[:reading|:empty]}; the suffix selects the key kind (default: whole source). */
    static Hypotheses loadHypotheses(String spec) throws IOException {
        String[] nr = Py.split2(spec, "=");
        String name = nr[0];
        String rest = nr[1];
        String kind = "source";
        for (String suffix : new String[] {"reading", "empty"}) {
            if (rest.endsWith(":" + suffix)) {
                kind = suffix;
                rest = rest.substring(0, rest.length() - suffix.length() - 1);
            }
        }
        Map<String, String> table = new HashMap<>();
        for (String line : Py.readLines(rest)) {
            String[] so = Py.split2(line, "\t");
            table.put(so[0], so[1].replace("|", ""));
        }
        return new Hypotheses(name, kind, table);
    }

    private static void progress(PrintStream err, int index, int total) {
        if (index % 500 == 0) {
            err.print("  " + index + "/" + total + "\n");
            err.flush();
        }
    }

    /** Splits the source into alternating kana and non-kana runs. */
    static List<Run> runs(String source) {
        List<Run> out = new ArrayList<>();
        int position = 0;
        Matcher m = KANA_RUN.matcher(source);
        while (m.find()) {
            if (m.start() > position) {
                out.add(new Run(false, source.substring(position, m.start())));
            }
            out.add(new Run(true, m.group()));
            position = m.end();
        }
        if (position < source.length()) {
            out.add(new Run(false, source.substring(position)));
        }
        return out;
    }

    /** One summary line: CER and exact-match rate for all, kana-only and other rows. */
    static String summarise(String name, List<Row> rows, boolean normalise) {
        String[] labels = {"all", "kana only", "with other chars"};
        RowFilter[] keeps = {r -> true, Row::pure, r -> !r.pure()};
        List<String> parts = new ArrayList<>();
        for (int k = 0; k < 3; k++) {
            List<Row> chosen = new ArrayList<>();
            for (Row r : rows) {
                if (keeps[k].keep(r)) {
                    chosen.add(r);
                }
            }
            long errors = 0;
            long chars = 0;
            long exact = 0;
            for (Row r : chosen) {
                String o = normalise ? fold(r.output()) : r.output();
                String ref = normalise ? fold(r.reference()) : r.reference();
                errors += Py.editDistance(o, ref);
            }
            for (Row r : chosen) {
                String ref = normalise ? fold(r.reference()) : r.reference();
                chars += Py.len(ref);
            }
            for (Row r : chosen) {
                String o = normalise ? fold(r.output()) : r.output();
                String ref = normalise ? fold(r.reference()) : r.reference();
                if (o.equals(ref)) {
                    exact++;
                }
            }
            double cer = Py.div(errors, chars) * 100;
            double ex = Py.div(exact, chosen.size()) * 100;
            parts.add(labels[k] + ": n=" + chosen.size() + " CER " + Py.fixed(cer, 2) + "% exact " + Py.fixed(ex, 1) + "%");
        }
        return Py.padRight(name, 6) + " " + String.join(" | ", parts);
    }

    /** compare_systems.py main: args are test.tsv, model-hypotheses.tsv and an optional per-sentence output. */
    public static int systems(String[] args, Converter mozc, Converter anthy, PrintStream out, PrintStream err)
            throws IOException {
        String testPath = args[0];
        String modelPath = args[1];
        String outPath = args.length > 2 ? args[2] : null;

        List<String[]> sentences = new ArrayList<>();
        for (String line : Py.readLines(testPath)) {
            String[] st = Py.split2(line, "\t");
            sentences.add(new String[] {st[0], st[1].replace("|", "")});
        }
        Map<String, String> modelOutput = new HashMap<>();
        for (String line : Py.readLines(modelPath)) {
            String[] so = Py.split2(line, "\t");
            modelOutput.put(so[0], so[1].replace("|", ""));
        }

        String[] names = {"model", "Mozc", "Anthy"};
        Map<String, List<Row>> results = new LinkedHashMap<>();
        for (String n : names) {
            results.put(n, new ArrayList<>());
        }
        List<String[]> detail = new ArrayList<>();
        int index = 0;
        for (String[] sr : sentences) {
            index++;
            String source = sr[0];
            String reference = sr[1];
            boolean pure = KANA_RUN.matcher(source).matches();
            String[] outputs = {
                modelOutput.getOrDefault(source, ""),
                convertByRuns(source, mozc),
                convertByRuns(source, anthy),
            };
            for (int i = 0; i < 3; i++) {
                results.get(names[i]).add(new Row(pure, reference, outputs[i]));
            }
            detail.add(new String[] {source, reference, outputs[0], outputs[1], outputs[2]});
            progress(err, index, sentences.size());
        }

        for (boolean normalise : new boolean[] {false, true}) {
            out.print((normalise ? "symbols folded" : "raw text") + "\n");
            for (String name : names) {
                out.print("  " + summarise(name, results.get(name), normalise) + "\n");
            }
        }
        if (outPath != null) {
            StringBuilder b = new StringBuilder("source\treference\tmodel\tMozc\tAnthy\n");
            for (String[] row : detail) {
                b.append(String.join("\t", row)).append('\n');
            }
            writeFile(outPath, b);
        }
        return 0;
    }

    private static void writeFile(String path, StringBuilder content) throws IOException {
        Files.write(Path.of(path), content.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Converts a string of kana (one engine). */
    @FunctionalInterface
    public interface Converter {
        String convert(String kana) throws IOException;
    }

    /** One piece of a source: kana or other. */
    record Run(boolean kana, String text) {}

    /** One compared sentence: is the source pure kana, the reference and the system output. */
    record Row(boolean pure, String reference, String output) {}

    /** Selects the rows that go into one summary column. */
    interface RowFilter {
        boolean keep(Row r);
    }

    /** One hypotheses table of compare_cut.py: the lookup key is the source, the reading or SEP_CHAR + reading. */
    record Hypotheses(String name, String kind, Map<String, String> table) {}
}
