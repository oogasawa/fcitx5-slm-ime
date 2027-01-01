package com.github.oogasawa.slmime.dataprocessing.pairs;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The command {@code read-kanji}: has a language model read the text of every row of a benchmark, as it is, and
 * writes the readings of the model in the layout of the benchmark, so that they can be compared with the readings of
 * other models by {@link CompareReadings}.
 *
 * <p>Usage: {@code java -cp pairs-VERSION.jar com.github.oogasawa.slmime.dataprocessing.pairs.ReadKanji URL MODEL
 * WORKERS LINES MAX_TOKENS BENCHMARK OUT_DIR [PIECES]}. BENCHMARK is a file of rows
 * {@code reading TAB text TAB page TAB source} under a header, the text cut into bunsetsu with {@code |}. LINES is the
 * number of rows asked in one request and MAX_TOKENS the most tokens of one answer. The rows are cut into pieces of
 * {@value #PIECE_ROWS} rows, {@code OUT_DIR/in/part_NNNNN.tsv}; WORKERS pieces are sent at a time, and the readings of a
 * piece go to {@code OUT_DIR/parts/part_NNNNN_pairs.tsv}, the layout that {@code clean-readings} reads. A piece whose
 * output is there is not read again, so the command can be run again after a stop. PIECES, when given, reads only the
 * first PIECES pieces, to look at the answers before the rest. When every piece is there, the pieces are joined into
 * {@code OUT_DIR/readings.tsv}, with the rows of the benchmark in the same order.
 *
 * <p>The exit code is 0 when every piece asked for is there, 1 when some piece failed, and 2 for wrong arguments.
 */
public final class ReadKanji {

    /** Logger of this class. */
    private static final Logger LOG = Logger.getLogger(ReadKanji.class.getName());

    /**
     * The number of rows of a piece.
     *
     * <p>The unit is rows. A piece is what a stop loses and what the first look reads, so 100 rows are the 100
     * sentences read first. Chosen by hand; no measurement is recorded.
     */
    static final int PIECE_ROWS = 100;

    /** Not used; the class only has static methods. */
    private ReadKanji() {
    }

    /**
     * Runs the command; see the class comment for the arguments.
     *
     * @param args the arguments
     * @throws IOException if a file cannot be read or written
     */
    public static void main(String[] args) throws IOException {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    /**
     * Runs the command of {@link #main}.
     *
     * @param args the arguments; seven or eight of them
     * @return the exit code
     * @throws IOException if a file cannot be read or written
     */
    static int run(String[] args) throws IOException {
        if (args.length != 7 && args.length != 8) {
            LOG.severe("usage: ReadKanji URL MODEL WORKERS LINES MAX_TOKENS BENCHMARK OUT_DIR [PIECES]");
            return 2;
        }
        String url = args[0];
        String model = args[1];
        int workers = Integer.parseInt(args[2]);
        int lines = Integer.parseInt(args[3]);
        int maxTokens = Integer.parseInt(args[4]);
        Path benchmark = Path.of(args[5]);
        Path outDir = Path.of(args[6]);
        List<Path> pieces = cut(benchmark, outDir.resolve("in"));
        List<Path> asked = args.length == 8 ? pieces.subList(0, Math.min(Integer.parseInt(args[7]), pieces.size()))
                : pieces;
        Path partsDir = outDir.resolve("parts");
        Files.createDirectories(partsDir);
        Function<Path, Path> outOf = piece -> MakePairs.pairsOf(piece, partsDir);
        int failed = read(url, model, workers, lines, maxTokens, asked, outOf);
        if (failed > 0) {
            return 1;
        }
        if (asked.size() == pieces.size()) {
            join(pieces, outOf, outDir.resolve("readings.tsv"));
        }
        return 0;
    }

    /**
     * Cuts a benchmark into pieces of {@value #PIECE_ROWS} rows, each with the header of the benchmark.
     *
     * <p>The pieces are written again at every run, with the same content for the same benchmark.
     *
     * @param benchmark the benchmark
     * @param dir the directory of the pieces; it is made if it is missing
     * @return the pieces, in the order of the rows
     * @throws IOException if a file cannot be read or written, or a row has fewer than four columns or an empty text
     */
    static List<Path> cut(Path benchmark, Path dir) throws IOException {
        List<String> lines = Files.readAllLines(benchmark, StandardCharsets.UTF_8);
        String header = lines.get(0);
        List<String> rows = lines.subList(1, lines.size());
        for (int i = 0; i < rows.size(); i++) {
            String[] columns = rows.get(i).split("\t", -1);
            if (columns.length < 4 || columns[1].isBlank()) {
                throw new IOException("row " + (i + 2) + " of " + benchmark + " has no text or fewer than 4 columns");
            }
        }
        Files.createDirectories(dir);
        List<Path> pieces = new ArrayList<>();
        for (int from = 0; from < rows.size(); from += PIECE_ROWS) {
            Path piece = dir.resolve(String.format("part_%05d.tsv", from / PIECE_ROWS));
            List<String> content = new ArrayList<>();
            content.add(header);
            content.addAll(rows.subList(from, Math.min(from + PIECE_ROWS, rows.size())));
            Files.write(piece, content, StandardCharsets.UTF_8);
            pieces.add(piece);
        }
        return pieces;
    }

    /**
     * Reads the pieces whose output is not there, {@code workers} at a time, each reader an actor.
     *
     * @param url the chat completions URL
     * @param model the model the server serves
     * @param workers the number of pieces read at a time; at least 1
     * @param lines the number of rows asked in one request
     * @param maxTokens the most tokens of one answer
     * @param pieces the pieces
     * @param outOf gives the output file of a piece
     * @return the number of pieces that are still missing at the end
     */
    static int read(String url, String model, int workers, int lines, int maxTokens, List<Path> pieces,
            Function<Path, Path> outOf) {
        if (workers < 1) {
            throw new IllegalArgumentException("WORKERS must be at least 1: " + workers);
        }
        ActorSystem system = new ActorSystem("read-kanji", workers);
        try {
            ActorRef<ChunkList> list = system.actorOf("pieces", new ChunkList(pieces, outOf));
            int toRead = list.ask(ChunkList::size).join();
            LOG.log(Level.INFO, "pieces to read: {0} of {1}", new Object[] {toRead, pieces.size()});
            List<CompletableFuture<Integer>> readers = new ArrayList<>();
            for (int i = 1; i <= workers; i++) {
                ActorRef<PieceReader> reader = system.actorOf("reader-" + i,
                        new PieceReader(new VllmClient(url, model, lines, maxTokens, true), outOf, "w" + i));
                readers.add(reader.ask(r -> r.drain(list)));
            }
            int made = readers.stream().mapToInt(CompletableFuture::join).sum();
            int missing = toRead - made;
            System.out.println("pieces read: " + made + ", missing: " + missing);
            return missing;
        } finally {
            system.terminate();
        }
    }

    /**
     * Joins the outputs of the pieces into one file with one header.
     *
     * @param pieces the pieces, in the order of the rows
     * @param outOf gives the output file of a piece
     * @param file the joined file
     * @throws IOException if a file cannot be read or written
     */
    static void join(List<Path> pieces, Function<Path, Path> outOf, Path file) throws IOException {
        List<String> all = new ArrayList<>();
        for (Path piece : pieces) {
            List<String> lines = Files.readAllLines(outOf.apply(piece), StandardCharsets.UTF_8);
            if (all.isEmpty()) {
                all.add(lines.get(0));
            }
            all.addAll(lines.subList(1, lines.size()));
        }
        Files.write(file, all, StandardCharsets.UTF_8);
    }
}
