package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.github.oogasawa.slmime.dataprocessing.prod.PyRandom;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Java version of {@code fineweb/make_chunks.py}: a sample of the Japanese part of FineWeb-2 as chunk files. */
public final class MakeChunks {

    public static final String REPO_ID = "HuggingFaceFW/fineweb-2";
    public static final String DATA_DIR = "data/jpn_Jpan/train";

    /** The command line options of the Python program. */
    public static final class Config {
        public Path outDir;
        public String revision = "main";
        public int rowGroupsPerFile = 3;
        public long seed = 1;
        public int runLength = 10;
        public int chunkSentences = 450;
        public long targetSentences = 3300000;
        public int maxFiles = 0;
        public int firstChunk = 0;
        public Path exclude;
    }

    private final Config cfg;
    private final DatasetSource source;
    private final PrintStream out;
    private final PrintStream err;

    public MakeChunks(Config cfg, DatasetSource source, PrintStream out, PrintStream err) {
        this.cfg = cfg;
        this.source = source;
        this.out = out;
        this.err = err;
    }

    /** {@code "%s" % x}: None for null. */
    private static String str(String s) {
        return s == null ? "None" : s;
    }

    /** An {@link IOException} of the writer, wrapped so that it is not taken for a file that cannot be read. */
    private static final class WriteFailure extends RuntimeException {
        WriteFailure(IOException cause) {
            super(cause);
        }
    }

    /** {@code ChunkWriter}. */
    private static final class ChunkWriter {
        final Path outDir;
        final int limit;
        final int first;
        int index;
        int count;
        int page;
        String name;
        BufferedWriter chunk;
        long totalSentences;
        long totalRuns;
        final BufferedWriter prov;

        ChunkWriter(Path outDir, int chunkSentences, int firstChunk) throws IOException {
            this.outDir = outDir;
            this.limit = chunkSentences;
            this.first = firstChunk;
            this.index = firstChunk;
            this.prov = Files.newBufferedWriter(outDir.resolve("provenance.tsv"));
            prov.write("chunk\tpage\tdocument_id\turl\tdump\n");
        }

        void open() throws IOException {
            if (chunk != null) {
                chunk.close();
            }
            name = String.format("fw_%07d", index);
            index++;
            chunk = Files.newBufferedWriter(outDir.resolve(name + ".tsv"));
            chunk.write("hiragana\tkanji\tpage\n");
            count = 0;
            page = 0;
        }

        void writeRun(List<String> run, String docId, String url, String dump) throws IOException {
            if (chunk == null || count >= limit) {
                open();
            }
            page++;
            for (String s : run) {
                chunk.write("\t" + s + "\t" + page + "\n");
            }
            count += run.size();
            totalSentences += run.size();
            totalRuns++;
            prov.write(name + "\t" + page + "\t" + str(docId) + "\t" + url + "\t" + str(dump) + "\n");
        }

        void close() throws IOException {
            if (chunk != null) {
                chunk.close();
            }
            prov.close();
        }
    }

    public void run() throws IOException {
        Files.createDirectories(cfg.outDir);
        String commit = source.commitOf(cfg.revision);
        Files.writeString(cfg.outDir.resolve("source.tsv"),
                "dataset\trevision\tcommit\n" + REPO_ID + "\t" + cfg.revision + "\t" + commit + "\n");
        out.println("dataset " + REPO_ID + ", revision " + cfg.revision + ", commit " + commit);
        List<String> files = source.parquetFiles(commit);
        if (cfg.maxFiles != 0) {
            files = files.subList(0, Math.min(cfg.maxFiles, files.size()));
        }
        Set<Long> seen = new HashSet<>();
        Set<String> excludedDocs = new HashSet<>();
        if (cfg.exclude != null) {
            List<String> prov = PyText.readLines(cfg.exclude.resolve("provenance.tsv"));
            for (String line : prov.subList(Math.min(1, prov.size()), prov.size())) {
                excludedDocs.add(PyText.split(line, "\t").get(2));
            }
            List<Path> names;
            try (Stream<Path> s = Files.list(cfg.exclude)) {
                names = s.toList();   // the order does not matter: the result is a set
            }
            for (Path p : names) {
                String n = p.getFileName().toString();
                if (n.startsWith("fw_") && n.endsWith(".tsv")) {
                    for (String line : PyText.readLines(p)) {
                        List<String> columns = PyText.split(PyText.rstripNewlines(line), "\t");
                        if (columns.size() > 1 && !columns.get(1).isEmpty() && !columns.get(1).equals("kanji")) {
                            seen.add(PyText.hash8(columns.get(1)));
                        }
                    }
                }
            }
            out.println("excluded: " + excludedDocs.size() + " documents, " + seen.size() + " sentences of "
                    + cfg.exclude);
        }
        ChunkWriter writer = new ChunkWriter(cfg.outDir, cfg.chunkSentences, cfg.firstChunk);
        Map<String, Integer> reasons = new LinkedHashMap<>();
        long docsSeen = 0;
        long docsUsed = 0;
        long dupRuns = 0;
        long started = System.nanoTime();
        try {
            for (int fi = 0; fi < files.size(); fi++) {
                String name = files.get(fi);
                PyRandom rng = new PyRandom(cfg.seed * 1000003L + fi);
                try (RangeSource src = source.open(commit, name)) {
                    ParquetStrings pf = new ParquetStrings(src);
                    int n = pf.numRowGroups();
                    List<Integer> all = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        all.add(i);
                    }
                    List<Integer> groups = rng.sample(all, Math.min(cfg.rowGroupsPerFile, n));
                    for (int g : groups) {
                        String[] texts = pf.readColumn(g, "text");
                        String[] ids = pf.readColumn(g, "id");
                        String[] urls = pf.readColumn(g, "url");
                        String[] dumps = pf.readColumn(g, "dump");
                        List<Integer> order = new ArrayList<>();
                        for (int i = 0; i < texts.length; i++) {
                            order.add(i);
                        }
                        rng.shuffle(order);
                        for (int i : order) {
                            docsSeen++;
                            if (excludedDocs.contains(ids[i])) {
                                continue;
                            }
                            if (texts[i] == null) {
                                throw new NullPointerException("text is null (AttributeError in Python)");
                            }
                            List<String> run = ChunkText.pickRun(ChunkText.sentencesOf(texts[i]), rng, cfg.runLength,
                                    reasons);
                            if (run == null) {
                                continue;
                            }
                            long[] hashes = new long[run.size()];
                            boolean anySeen = false;
                            for (int k = 0; k < hashes.length; k++) {
                                hashes[k] = PyText.hash8(run.get(k));
                                anySeen |= seen.contains(hashes[k]);
                            }
                            if (anySeen) {
                                dupRuns++;
                                continue;
                            }
                            for (long h : hashes) {
                                seen.add(h);
                            }
                            docsUsed++;
                            if (urls[i] == null) {
                                throw new NullPointerException("url is null (AttributeError in Python)");
                            }
                            try {
                                writer.writeRun(run, ids[i], urls[i].replace("\t", " "), dumps[i]);
                            } catch (IOException e) {
                                throw new WriteFailure(e);
                            }
                        }
                    }
                } catch (WriteFailure e) {   // a full disk is not a reason to go on with the next file
                    throw (IOException) e.getCause();
                } catch (Exception e) {   // a file that cannot be read is skipped; the next file goes on
                    err.println("skip " + name + ": " + e);
                }
                out.println(String.format("file %d/%d %s: sentences=%d runs=%d chunks=%d elapsed=%.0fs", fi + 1,
                        files.size(), name, writer.totalSentences, writer.totalRuns, writer.index - writer.first,
                        (System.nanoTime() - started) / 1e9));
                if (writer.totalSentences >= cfg.targetSentences) {
                    break;
                }
            }
        } finally {
            writer.close();
        }
        out.println("documents seen=" + docsSeen + ", runs taken=" + docsUsed + ", runs dropped as repeats=" + dupRuns);
        out.println("sentences=" + writer.totalSentences + " chunks=" + (writer.index - writer.first));
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(reasons.entrySet());
        sorted.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('\'').append(sorted.get(i).getKey()).append("': ").append(sorted.get(i).getValue());
        }
        out.println("sentences dropped, by reason: " + sb.append('}'));
    }
}
