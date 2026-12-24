package com.github.oogasawa.slmime.dataprocessing.pairs;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Has a language model write the pairs of a reading and a sentence, both cut into phrasal units (bunsetsu), for the
 * chunks of sentences in a list. Several chunks are sent at a time, one by each maker; the work is waiting for the
 * server, which answers several requests at once.
 *
 * <p>Usage: {@code java -jar pairs-VERSION-shaded.jar URL MODEL WORKERS ORDER_FILE OUT_DIR}. URL is the chat completions URL
 * of an OpenAI-compatible server; ORDER_FILE has one chunk file per line, written by WikiToChunks (module corpus) or
 * fineweb/make_chunks.py; OUT_DIR gets CHUNK_pairs.tsv for every chunk. A chunk whose pairs are there is skipped, so
 * the program can be run again after a failure. The exit code is 1 when some chunk failed, and 2 for wrong arguments.</p>
 *
 * <p>This is the entry class of the module; it uses {@link ChunkList}, {@link ChunkMaker} and {@link Endpoint}, and
 * the scripts of the data processing call it. It keeps no state of its own, so the static methods can be called
 * from several threads, but two runs must not write the same output directory.
 */
public final class MakePairs {

    /** Logger of this class; it receives the usage message and the counts of a run. */
    private static final Logger LOG = Logger.getLogger(MakePairs.class.getName());

    /** Not used; the class only has static methods. */
    private MakePairs() {
    }

    /**
     * Makes the pairs of the chunks in an order file; see the class comment for the arguments.
     *
     * <p>It ends the JVM with the exit code of {@link #run(String[])} when that is not 0.
     *
     * @param args {@code URL=MODEL=WORKERS[,...] ORDER_FILE OUT_DIR}, or {@code URL MODEL WORKERS ORDER_FILE OUT_DIR}
     * @throws IOException if the order file cannot be read or the output directory cannot be made
     * @throws NumberFormatException if WORKERS is not a number
     * @throws IllegalArgumentException if WORKERS is below 1 or an endpoint is not of the form
     *     {@code URL=MODEL=WORKERS}
     */
    public static void main(String[] args) throws IOException {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    /**
     * Runs the program of {@link #main}.
     *
     * @param args the arguments of the program; three or five of them
     * @return the exit code of the program: 0 when every chunk is made or was there, 1 when some chunk failed, 2 when
     *     the arguments are wrong (a count other than three or five, or an empty URL or MODEL)
     * @throws IOException if the order file cannot be read or the output directory cannot be made
     * @throws NumberFormatException if WORKERS is not a number
     * @throws IllegalArgumentException if WORKERS is below 1 or an endpoint is not of the form
     *     {@code URL=MODEL=WORKERS}
     */
    static int run(String[] args) throws IOException {
        if (args.length == 3) {
            List<Endpoint> endpoints = Arrays.stream(args[0].split(",")).map(Endpoint::parse).toList();
            List<Path> order = Files.readAllLines(Path.of(args[1])).stream()
                    .filter(line -> !line.isBlank()).map(Path::of).toList();
            Path dir = Path.of(args[2]);
            Files.createDirectories(dir);
            return makeCounting(endpoints, order, chunk -> pairsOf(chunk, dir)).failed() > 0 ? 1 : 0;
        }
        if (args.length != 5) {
            LOG.severe("usage: MakePairs URL MODEL WORKERS ORDER_FILE OUT_DIR  or  MakePairs URL=MODEL=WORKERS[,URL=MODEL=WORKERS...] ORDER_FILE OUT_DIR");
            return 2;
        }
        String url = args[0];
        String model = args[1];
        if (url.isBlank() || model.isBlank()) {
            LOG.severe("MakePairs: URL and MODEL must not be empty");
            return 2;
        }
        int workers = Integer.parseInt(args[2]);
        List<Path> chunks = Files.readAllLines(Path.of(args[3])).stream()
                .filter(line -> !line.isBlank()).map(Path::of).toList();
        Path outDir = Path.of(args[4]);
        Files.createDirectories(outDir);
        Function<Path, Path> pairsOf = chunk -> pairsOf(chunk, outDir);
        return makeCounting(List.of(new Endpoint(url, model, workers)), chunks, pairsOf).failed() > 0 ? 1 : 0;
    }

    /**
     * Makes {@code OUT_DIR/CHUNK_pairs.tsv} for every chunk whose pairs are not there yet, sending {@code workers}
     * chunks at a time; returns the number of chunks made.
     *
     * @param url the chat completions URL of an OpenAI-compatible server
     * @param model the name of the model that the server serves
     * @param workers the number of chunks sent at a time; at least 1
     * @param chunks the chunk files
     * @param outDir the directory that gets the pairs files; it is made if it is missing
     * @return the number of chunks made; chunks that failed are not counted
     * @throws IOException if the directory cannot be made
     * @throws IllegalArgumentException if {@code workers} is below 1
     */
    public static int make(String url, String model, int workers, List<Path> chunks, Path outDir) throws IOException {
        Files.createDirectories(outDir);
        return make(url, model, workers, chunks, chunk -> pairsOf(chunk, outDir));
    }

    /**
     * Makes the pairs of every chunk at {@code pairsOf.apply(chunk)}, the caller deciding the names, for the chunks
     * whose pairs are not there yet; returns the number of chunks made.
     *
     * @param url the chat completions URL of an OpenAI-compatible server
     * @param model the name of the model that the server serves
     * @param workers the number of chunks sent at a time; at least 1
     * @param chunks the chunk files
     * @param pairsOf gives the pairs file of a chunk
     * @return the number of chunks made; chunks that failed are not counted
     * @throws IllegalArgumentException if {@code workers} is below 1
     */
    public static int make(String url, String model, int workers, List<Path> chunks, Function<Path, Path> pairsOf) {
        return make(List.of(new Endpoint(url, model, workers)), chunks, pairsOf);
    }

    /**
     * Makes the pairs of every chunk at {@code pairsOf.apply(chunk)} for the chunks whose pairs are not there yet,
     * sending chunks to several servers at once: every endpoint has its own makers, and all makers take chunks from
     * one list. A maker whose server stops answering gives up after three chunks in a row, and the other makers
     * go on with the rest of the list.
     *
     * @param endpoints the servers, with the number of chunks sent to each at a time
     * @param chunks    the chunks
     * @param pairsOf   gives the file of the pairs of a chunk
     * @return the number of chunks made
     */
    public static int make(List<Endpoint> endpoints, List<Path> chunks, Function<Path, Path> pairsOf) {
        return makeCounting(endpoints, chunks, pairsOf).made();
    }

    /**
     * Makes the pairs like {@link #make(List, List, Function)}, and counts the chunks that failed as well.
     *
     * <p>It prints {@code chunks made: M, left: L, failed: F} to stdout at the end. A chunk that failed was taken from
     * the list, so it is counted as failed and not as left; a chunk is left when all the makers gave up before they
     * reached it.
     *
     * @param endpoints the servers, with the number of chunks sent to each at a time
     * @param chunks the chunk files
     * @param pairsOf gives the pairs file of a chunk
     * @return the number of chunks made and the number that failed
     */
    private static Outcome makeCounting(List<Endpoint> endpoints, List<Path> chunks, Function<Path, Path> pairsOf) {
        int total = endpoints.stream().mapToInt(Endpoint::workers).sum();
        ActorSystem system = new ActorSystem("pairs", total);
        try {
            ActorRef<ChunkList> list = system.actorOf("chunks", new ChunkList(chunks, pairsOf));
            int toMake = list.ask(ChunkList::size).join();
            LOG.log(Level.INFO, "chunks to make: {0} of {1}", new Object[] {toMake, chunks.size()});
            List<CompletableFuture<Integer>> makers = new ArrayList<>();
            int number = 0;
            for (Endpoint endpoint : endpoints) {
                for (int i = 0; i < endpoint.workers(); i++) {
                    number++;
                    ActorRef<ChunkMaker> maker = system.actorOf("maker-" + number,
                            new ChunkMaker(endpoint.url(), endpoint.model(), pairsOf, "w" + number));
                    makers.add(maker.ask(m -> m.drain(list)));
                }
            }
            int made = makers.stream().mapToInt(CompletableFuture::join).sum();
            int left = list.ask(ChunkList::size).join();
            // A chunk that failed was taken from the list, so it is not in 'left'; it is the chunks not made.
            int failed = toMake - made - left;
            System.out.println("chunks made: " + made + ", left: " + left + ", failed: " + failed);
            if (failed > 0) {
                LOG.log(Level.SEVERE, "{0} chunks failed; they are made again when the program is run again", failed);
            }
            return new Outcome(made, failed);
        } finally {
            system.terminate();
        }
    }

    /**
     * The result of a run: the chunks made, and the chunks that were taken and failed.
     *
     * @param made the number of chunks made
     * @param failed the number of chunks that were taken from the list and not made
     */
    private record Outcome(int made, int failed) {
    }

    /**
     * Returns the file of the pairs of a chunk.
     *
     * @param chunk the chunk file, such as {@code wiki_0000001.tsv}
     * @param outDir the directory of the pairs files
     * @return {@code outDir/wiki_0000001_pairs.tsv}: the name without {@code .tsv}, with {@code _pairs.tsv}
     */
    public static Path pairsOf(Path chunk, Path outDir) {
        String name = chunk.getFileName().toString().replaceFirst("\\.tsv$", "");
        return outDir.resolve(name + "_pairs.tsv");
    }

    /**
     * A server that answers chat completions, and how many chunks are sent to it at a time.
     *
     * @param url     the chat completions URL of an OpenAI-compatible server
     * @param model   the model name the server serves
     * @param workers the number of chunks sent to this server at a time
     */
    public record Endpoint(String url, String model, int workers) {

        /**
         * Checks the number of workers.
         *
         * @throws IllegalArgumentException if {@code workers} is below 1, which would send no chunk at all
         */
        public Endpoint {
            if (workers < 1) {
                throw new IllegalArgumentException("WORKERS must be at least 1: " + workers);
            }
        }

        /**
         * Reads {@code URL=MODEL=WORKERS}, the form of the command-line argument.
         *
         * @param text the argument
         * @return the endpoint
         * @throws IllegalArgumentException if the text is not of that form
         */
        public static Endpoint parse(String text) {
            // The URL may have '=' in its query, so the model and the workers are cut off from the end.
            int last = text.lastIndexOf('=');
            int middle = last > 0 ? text.lastIndexOf('=', last - 1) : -1;
            if (middle <= 0 || text.substring(0, middle).isBlank() || text.substring(middle + 1, last).isBlank()) {
                throw new IllegalArgumentException("not URL=MODEL=WORKERS: " + text);
            }
            int workers = Integer.parseInt(text.substring(last + 1).trim());
            return new Endpoint(text.substring(0, middle).trim(), text.substring(middle + 1, last).trim(), workers);
        }
    }
}
