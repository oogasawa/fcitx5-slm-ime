package com.github.oogasawa.slmime.dataprocessing.prod;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength.PyText;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Turns a context data file ({@code source TAB target}, the source being {@code context U+001F reading}) into
 * requests for {@code conversion-dump} of the C++ engine, one {@code /api/segment-convert} request per chosen row.
 * The whole reading goes into one request: the engine cuts a long reading into pieces itself.
 *
 * <p>Arguments: {@code SOURCE.tsv REQUESTS.jsonl SELECTED.tsv [--count N] [--max-source-len N] [--plain-out FILE]}.
 * The rows are chosen as {@code eval/greedy_check.py} does: the rows whose source is longer than
 * {@code --max-source-len} code points are left out (all rows are kept when the option is absent), then every
 * {@code step}-th row with {@code step = max(1, rows / count)}, the first {@code count} of them. A {@code count} of 0
 * (the default is 300) chooses every row. {@code SELECTED.tsv} receives the chosen rows unchanged;
 * {@code --plain-out} receives {@code reading TAB target without the bunsetsu marks}, the input of the
 * {@code compare-systems mozc} and {@code compare-systems anthy} operations.
 */
public final class EngineRequestsOp implements Operation {

    private static final Logger LOG = Logger.getLogger(EngineRequestsOp.class.getName());

    /** The separator between the context and the reading in a source. */
    static final char SEP = '\u001f';

    @Override
    public String name() {
        return "engine-requests";
    }

    @Override
    public String usage() {
        return "SOURCE.tsv REQUESTS.jsonl SELECTED.tsv [--count N] [--max-source-len N] [--plain-out FILE]"
                + "  writes engine requests for the chosen rows of a context data file";
    }

    @Override
    public int run(String[] args) throws Exception {
        if (args.length < 3) {
            throw new IllegalArgumentException("usage: " + usage());
        }
        int count = 300;
        long maxSourceLen = -1;
        Path plainOut = null;
        for (int i = 3; i < args.length; i++) {
            if (args[i].equals("--count") && i + 1 < args.length) {
                count = Integer.parseInt(args[++i]);
            } else if (args[i].equals("--max-source-len") && i + 1 < args.length) {
                maxSourceLen = Long.parseLong(args[++i]);
            } else if (args[i].equals("--plain-out") && i + 1 < args.length) {
                plainOut = Path.of(args[++i]);
            } else {
                throw new IllegalArgumentException("unrecognized argument: " + args[i]);
            }
        }
        List<String> chosen = choose(PyText.readLines(Path.of(args[0])), count, maxSourceLen);
        ObjectMapper mapper = new ObjectMapper();
        StringBuilder requests = new StringBuilder();
        StringBuilder selected = new StringBuilder();
        StringBuilder plain = new StringBuilder();
        for (String line : chosen) {
            String source = line.substring(0, line.indexOf('\t'));
            String target = line.substring(line.indexOf('\t') + 1);
            requests.append(request(mapper, source)).append('\n');
            selected.append(line).append('\n');
            plain.append(reading(source)).append('\t').append(target.replace("|", "")).append('\n');
        }
        Files.writeString(Path.of(args[1]), requests, StandardCharsets.UTF_8);
        Files.writeString(Path.of(args[2]), selected, StandardCharsets.UTF_8);
        if (plainOut != null) {
            Files.writeString(plainOut, plain, StandardCharsets.UTF_8);
        }
        LOG.info("chose " + chosen.size() + " rows");
        return 0;
    }

    /** The chosen lines, without their line ends. Lines without a tab are skipped. */
    static List<String> choose(List<String> lines, int count, long maxSourceLen) {
        List<String> rows = new ArrayList<>();
        for (String raw : lines) {
            String line = PyText.rstripNewline(raw);
            int tab = line.indexOf('\t');
            if (tab < 0) {
                continue;
            }
            String source = line.substring(0, tab);
            if (maxSourceLen >= 0 && source.codePointCount(0, source.length()) > maxSourceLen) {
                continue;
            }
            rows.add(line);
        }
        if (count == 0) {
            return rows;
        }
        int step = Math.max(1, rows.size() / count);
        List<String> chosen = new ArrayList<>();
        for (int i = 0; i < rows.size() && chosen.size() < count; i += step) {
            chosen.add(rows.get(i));
        }
        return chosen;
    }

    /** The reading of a source: the text after the last separator. */
    static String reading(String source) {
        return source.substring(source.lastIndexOf(SEP) + 1);
    }

    /** The context of a source: the text before the last separator (empty when there is none). */
    static String context(String source) {
        int sep = source.lastIndexOf(SEP);
        return sep < 0 ? "" : source.substring(0, sep);
    }

    private static String request(ObjectMapper mapper, String source) throws IOException {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("input", reading(source));
        request.put("context", context(source));
        request.put("n", 1);
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("path", "/api/segment-convert");
        line.put("request", request);
        return mapper.writeValueAsString(line);
    }
}
