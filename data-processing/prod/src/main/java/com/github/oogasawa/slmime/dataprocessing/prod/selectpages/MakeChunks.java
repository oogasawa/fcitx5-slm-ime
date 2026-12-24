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

/**
 * Java version of {@code fineweb/make_chunks.py}: a sample of the Japanese part of FineWeb-2 as chunk files.
 *
 * <p>The {@code select-pages chunks} command creates one instance and calls {@link #run} once; the instance reads
 * the data set through a {@link DatasetSource} and splits sentences with {@link ChunkText}. It uses the calling thread
 * only and is not thread-safe.
 */
public final class MakeChunks {
    /** The Hugging Face data set that is sampled. */
    public static final String REPO_ID = "HuggingFaceFW/fineweb-2";
    /** The directory of the Japanese training files in the data set. */
    public static final String DATA_DIR = "data/jpn_Jpan/train";

    /** The options. */
    private final Config cfg;
    /** Where the Parquet files come from. */
    private final DatasetSource source;
    /** The stream of the progress and summary lines. */
    private final PrintStream out;
    /** The stream of the lines about skipped files. */
    private final PrintStream err;

    /**
     * Creates the sampler.
     *
     * @param cfg    the options
     * @param source where the Parquet files come from
     * @param out    receives the progress and summary lines
     * @param err    receives the lines about files that were skipped
     */
    public MakeChunks(Config cfg, DatasetSource source, PrintStream out, PrintStream err) {
        this.cfg = cfg;
        this.source = source;
        this.out = out;
        this.err = err;
    }

    /**
     * Samples the data set: reads random row groups of each Parquet file, takes one run of sentences from each new
     * document and writes the chunk files, {@code provenance.tsv} and {@code source.tsv}. Stops when the target number
     * of sentences is reached or the files are used up.
     *
     * @throws IOException if a file of the output or of the exclusion directory cannot be written or read
     */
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
                            if (urls[i] == null) {
                                continue;   // only this document is left out: nothing of it is recorded as taken
                            }
                            for (long h : hashes) {
                                seen.add(h);
                            }
                            docsUsed++;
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

    /**
     * Writes a value as Python's {@code "%s" % x} does.
     *
     * @param s the value, or null
     * @return the value, or {@code None} for null
     */
    private static String str(String s) {
        return s == null ? "None" : s;
    }

    /**
     * The command line options of the Python program. The defaults of the numbers are chosen by hand; no measurement is
     * recorded. The fields are set by the caller before {@link MakeChunks#run}.
     */
    public static final class Config {
        /** The directory the chunk files are written to. */
        public Path outDir;
        /** The revision (branch, tag or commit) of the data set. */
        public String revision = "main";
        /** The number of row groups sampled from each Parquet file. */
        public int rowGroupsPerFile = 3;
        /** The seed of the random choices. */
        public long seed = 1;
        /** The maximum number of sentences taken from one document. */
        public int runLength = 10;
        /** The number of sentences at which a chunk file is closed and the next one is started. */
        public int chunkSentences = 450;
        /** The total number of sentences at which the sampling stops. */
        public long targetSentences = 3300000;
        /** The number of Parquet files to read at most; 0 means all. */
        public int maxFiles = 0;
        /** The number of the first chunk file written. */
        public int firstChunk = 0;
        /** A directory of earlier chunks whose documents and sentences are left out; null for none. */
        public Path exclude;
    }

    /** An {@link IOException} of the writer, wrapped so that it is not taken for a file that cannot be read. */
    private static final class WriteFailure extends RuntimeException {
        /**
         * Wraps the failure.
         *
         * @param cause the failure of the writer
         */
        WriteFailure(IOException cause) {
            super(cause);
        }
    }

    /**
     * Writes the chunk files {@code fw_0000000.tsv} and so on, and {@code provenance.tsv}. A chunk file is closed
     * when it has reached the limit of sentences and a run is written after that, so a run is never split between two
     * files. Used by one thread only.
     */
    private static final class ChunkWriter {
        /** The directory of the output. */
        final Path outDir;
        /** The number of sentences at which a chunk file is closed. */
        final int limit;
        /** The number of the first chunk file. */
        final int first;
        /** The number of the next chunk file. */
        int index;
        /** The number of sentences in the open chunk file. */
        int count;
        /** The number of the last page written to the open chunk file. */
        int page;
        /** The name of the open chunk file without its extension. */
        String name;
        /** The open chunk file; null before the first run. */
        BufferedWriter chunk;
        /** The number of sentences written to all chunk files. */
        long totalSentences;
        /** The number of runs written to all chunk files. */
        long totalRuns;
        /** The writer of {@code provenance.tsv}. */
        final BufferedWriter prov;

        /**
         * Opens {@code provenance.tsv} and writes its header line.
         *
         * @param outDir         the directory of the output; it exists
         * @param chunkSentences the number of sentences at which a chunk file is closed
         * @param firstChunk     the number of the first chunk file
         * @throws IOException if {@code provenance.tsv} cannot be created
         */
        ChunkWriter(Path outDir, int chunkSentences, int firstChunk) throws IOException {
            this.outDir = outDir;
            this.limit = chunkSentences;
            this.first = firstChunk;
            this.index = firstChunk;
            this.prov = Files.newBufferedWriter(outDir.resolve("provenance.tsv"));
            prov.write("chunk\tpage\tdocument_id\turl\tdump\n");
        }

        /**
         * Closes the open chunk file and {@code provenance.tsv}.
         *
         * @throws IOException if a file cannot be closed
         */
        void close() throws IOException {
            if (chunk != null) {
                chunk.close();
            }
            prov.close();
        }

        /**
         * Closes the open chunk file and starts the next one with its header line; the page count restarts at 0.
         *
         * @throws IOException if the file cannot be created
         */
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

        /**
         * Writes one run as one page: its sentences to the chunk file and one line to {@code provenance.tsv}.
         *
         * @param run   the sentences of the run
         * @param docId the id of the document, or null
         * @param url   the URL of the document, tabs already replaced
         * @param dump  the crawl name of the document, or null
         * @throws IOException if a line cannot be written
         */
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
    }
}
