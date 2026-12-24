package com.github.oogasawa.slmime.dataprocessing.prod;

import com.github.oogasawa.slmime.dataprocessing.prod.evalprep.PyText;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Java version of {@code prep/drop_eval_sentences.py}: removes from the training sentence files every row whose
 * sentence occurs in the evaluation files, so that the model is not trained on the sentences it is measured with.
 */
public final class DropEvalSentencesOp implements Operation {
    /** The usage text printed when too few arguments are given. */
    private static final String DOC = """
            Drop the evaluation sentences from the training sentence files.

            Usage:
                drop-eval-sentences EVAL_WIKI_DIR EVAL_FW_DIR INPUT_DIR [INPUT_DIR ...] OUT_DIR
            """;

    /** Creates the operation; it keeps no state. */
    public DropEvalSentencesOp() {
    }

    /**
     * Returns the chunk name of a file name: the name without {@code .tsv} and without a trailing {@code _pairs}.
     *
     * @param fileName a name that ends in {@code .tsv}
     * @return the chunk name
     */
    static String chunkName(String fileName) {
        String stem = fileName.substring(0, fileName.length() - ".tsv".length());
        if (stem.endsWith("_pairs")) {
            stem = stem.substring(0, stem.length() - "_pairs".length());
        }
        return stem;
    }

    /**
     * Counts the rows of a file, without its header line, whose sentence is an evaluation sentence.
     *
     * @param path          the file
     * @param evalSentences the evaluation sentences
     * @return the number of such rows
     * @throws IOException when the file cannot be read
     */
    private static int countEvalRows(Path path, Set<String> evalSentences) throws IOException {
        int n = 0;
        try (PyText.Lines in = PyText.open(path)) {
            in.next();
            String line;
            while ((line = in.next()) != null) {
                String s = sentence(line);
                if (s != null && evalSentences.contains(s)) {
                    n++;
                }
            }
        }
        return n;
    }

    @Override
    public String name() {
        return "drop-eval-sentences";
    }

    /**
     * Runs the operation on standard output and standard error.
     *
     * @param args see {@link #usage()}
     * @return the status of {@link #run(String[], PrintStream, PrintStream)}
     * @throws IOException when a file cannot be read or written
     */
    @Override
    public int run(String[] args) throws IOException {
        return run(args, System.out, System.err);
    }

    /**
     * Copies the training files with the evaluation sentences removed. Only the {@code .tsv} files whose names start
     * with {@code wiki_} or {@code fw_} are copied, and a chunk that is in the evaluation directories is left out. A
     * progress line is printed every 10000 files. A run that stops because an output file exists leaves the files
     * written before.
     *
     * @param args the arguments of the operation (see {@link #usage()})
     * @param out  receives the progress and summary lines
     * @param err  receives the usage text and the error message
     * @return 0 when no evaluation sentence is left in the output, 1 when some is, 2 on a usage error or when an output
     *         file already exists
     * @throws IOException when a file cannot be read or written
     */
    public static int run(String[] args, PrintStream out, PrintStream err) throws IOException {
        if (args.length < 4) {
            err.print(DOC + "\n");
            return 2;
        }
        List<Path> evalDirs = List.of(Path.of(args[0]), Path.of(args[1]));
        List<Path> inputDirs = new ArrayList<>();
        for (int i = 2; i < args.length - 1; i++) {
            inputDirs.add(Path.of(args[i]));
        }
        Path outDir = Path.of(args[args.length - 1]);

        Set<String> evalSentences = new HashSet<>();
        Set<String> evalChunks = new HashSet<>();
        for (Path d : evalDirs) {
            for (String name : tsvFiles(d)) {
                evalChunks.add(chunkName(name));
                try (PyText.Lines in = PyText.open(d.resolve(name))) {
                    in.next();
                    String line;
                    while ((line = in.next()) != null) {
                        String s = sentence(line);
                        if (s != null && !s.isEmpty()) {
                            evalSentences.add(s);
                        }
                    }
                }
            }
        }
        out.print("eval sentences=" + evalSentences.size() + " eval chunks=" + evalChunks.size() + "\n");
        out.flush();
        Files.createDirectories(outDir);

        long files = 0;
        long skipped = 0;
        long rowsIn = 0;
        long dropped = 0;
        long written = 0;
        long inOutput = 0;
        for (Path d : inputDirs) {
            for (String name : tsvFiles(d)) {
                if (!(name.startsWith("wiki_") || name.startsWith("fw_"))) {
                    continue;
                }
                if (evalChunks.contains(chunkName(name))) {
                    skipped++;
                    continue;
                }
                Path outPath = outDir.resolve(name);
                if (Files.exists(outPath)) {
                    err.print("output exists, refusing to overwrite: " + outDir + "/" + name + "\n");
                    return 2;
                }
                try (PyText.Lines src = PyText.open(d.resolve(name));
                     BufferedWriter dst = PyText.create(outPath)) {
                    String header = src.next();
                    if (header != null) {
                        dst.write(header);
                    }
                    String line;
                    while ((line = src.next()) != null) {
                        rowsIn++;
                        String s = sentence(line);
                        if (s != null && evalSentences.contains(s)) {
                            dropped++;
                            continue;
                        }
                        dst.write(line);
                        written++;
                    }
                }
                inOutput += countEvalRows(outPath, evalSentences);
                files++;
                if (files % 10000 == 0) {
                    out.print(files + " files, " + dropped + " rows dropped\n");
                    out.flush();
                }
            }
        }
        out.print("files=" + files + " skipped_eval_chunks=" + skipped + " rows_in=" + rowsIn + " rows_dropped=" + dropped
                + " rows_written=" + written + " eval_sentences_in_output=" + inOutput + "\n");
        out.flush();
        return inOutput == 0 ? 0 : 1;
    }

    /**
     * Returns the sentence of a row: column 2 ({@code kanji}) with the bunsetsu marks {@code |} removed.
     *
     * @param line a row of a pair file, with or without its line end
     * @return the sentence, or null when the line has fewer than two columns
     */
    public static String sentence(String line) {
        String stripped = PyText.rstripNewlines(line);
        int t1 = stripped.indexOf('\t');
        if (t1 < 0) {
            return null;
        }
        int t2 = stripped.indexOf('\t', t1 + 1);
        String col = t2 < 0 ? stripped.substring(t1 + 1) : stripped.substring(t1 + 1, t2);
        return col.replace("|", "");
    }

    /**
     * Returns the names of the {@code .tsv} files directly in a directory, in code point order.
     *
     * @param dir the directory
     * @return the file names
     * @throws IOException when the directory cannot be listed
     */
    static List<String> tsvFiles(Path dir) throws IOException {
        List<String> names = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.forEach(p -> {
                String n = p.getFileName().toString();
                if (n.endsWith(".tsv")) {
                    names.add(n);
                }
            });
        }
        names.sort(PyText.CODE_POINT_ORDER);
        return names;
    }

    @Override
    public String usage() {
        return "EVAL_WIKI_DIR EVAL_FW_DIR INPUT_DIR [INPUT_DIR ...] OUT_DIR: writes the wiki_*/fw_* .tsv files of the"
                + " input directories (except the evaluation chunks) to OUT_DIR without the rows whose kanji column"
                + " is an evaluation sentence";
    }
}
