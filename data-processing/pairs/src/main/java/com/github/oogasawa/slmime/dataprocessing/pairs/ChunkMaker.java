package com.github.oogasawa.slmime.dataprocessing.pairs;

import com.scivicslab.pojoactor.core.ActorRef;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Makes the pairs of one chunk after another, with its own connection to the language model. The steps of a chunk are
 * those of the workflow kana-kanji-pairs.yaml that made the pairs of the releases: for every page, the language model
 * cuts its sentences into phrasal units (bunsetsu), then writes the reading of every unit; a page whose step fails is
 * skipped. The pairs are written to a file of their own and get their name only when the chunk is done and gave at
 * least one pair, so that a chunk that failed as a whole is made again. A page whose step fails is left out of a chunk that
 * is saved, and such a chunk is not made again.
 *
 * <p>{@link MakePairs} makes one maker for each worker of each server and runs it as an actor, so one thread calls a
 * maker at a time; the makers share only the {@link ChunkList}. A maker uses {@link VllmClient}, {@link OcrPages}
 * and {@link PairWriter}. For example, for the chunk {@code wiki_0000001.tsv} it writes
 * {@code wiki_0000001_pairs.tsv.w3.tmp} first and renames it to {@code wiki_0000001_pairs.tsv} when the chunk is
 * done.
 */
public class ChunkMaker {

    /** Logger of this class; every message carries the {@link #tag} of the maker. */
    private static final Logger LOG = Logger.getLogger(ChunkMaker.class.getName());

    /**
     * The number of chunks that fail in a row after which a maker gives up, because the server is not answering.
     *
     * <p>The unit is chunks. With a smaller value a maker gives up after a short outage of the server; with a larger
     * value it keeps sending requests to a server that is down. Chosen by hand; no measurement is recorded.
     */
    private static final int GIVE_UP_AFTER = 3;

    /** The chat completions URL of the server this maker sends to. */
    private final String url;
    /** The name of the model that the server serves. */
    private final String model;
    /** Gives the pairs file of a chunk. */
    private final Function<Path, Path> pairsOf;
    /** The name of this maker, used in the names of the temporary files and in the log. */
    private final String tag;

    /**
     * Makes a maker that writes the pairs of a chunk to {@code pairsOf.apply(chunk)}.
     *
     * @param url the chat completions URL of an OpenAI-compatible server
     * @param model the name of the model that the server serves
     * @param pairsOf gives the pairs file of a chunk
     * @param tag the name of this maker; it must differ from the tags of the other makers, because it is part of the
     *     name of the temporary file
     */
    public ChunkMaker(String url, String model, Function<Path, Path> pairsOf, String tag) {
        this.url = url;
        this.model = model;
        this.pairsOf = pairsOf;
        this.tag = tag;
    }

    /**
     * Takes chunks from the list until it is empty, or until {@link #GIVE_UP_AFTER} chunks in a row failed.
     *
     * <p>It sends requests to the server for as long as it takes; the cost is the time of the model.
     *
     * @param chunks the list to take chunks from; the other makers take from it too
     * @return the number of chunks this maker made
     */
    public int drain(ActorRef<ChunkList> chunks) {
        int made = 0;
        int failedInARow = 0;
        log(Level.INFO, "start " + url + " " + model);
        while (failedInARow < GIVE_UP_AFTER) {
            Optional<Path> next = chunks.ask(ChunkList::next).join();
            if (next.isEmpty()) {
                break;
            }
            if (make(next.get())) {
                made++;
                failedInARow = 0;
            } else {
                failedInARow++;
            }
        }
        if (failedInARow < GIVE_UP_AFTER) {
            log(Level.INFO, "end made=" + made);
        } else {
            log(Level.WARNING, "abort: " + GIVE_UP_AFTER + " chunks in a row failed");
        }
        return made;
    }

    /**
     * Writes a message to the log with the tag of this maker.
     *
     * @param level the level of the message
     * @param message the message
     */
    private void log(Level level, String message) {
        LOG.log(level, "[{0}] {1}", new Object[] {tag, message});
    }

    /**
     * Makes the pairs of one chunk.
     *
     * <p>The pairs are written to a temporary file next to the pairs file, which is renamed to the pairs file only
     * when every page was handled without a write error and the file has a header and at least one pair; otherwise
     * the temporary file is deleted. A page whose language model step fails is left out.
     *
     * @param chunk the chunk file, whose rows hold the sentences and the page numbers
     * @return true if the pairs file was made; false if the chunk failed (the pairs file is then not made)
     */
    public boolean make(Path chunk) {
        Path out = pairsOf.apply(chunk);
        Path part = out.resolveSibling(out.getFileName() + "." + tag + ".tmp");
        log(Level.INFO, "START " + chunk.getFileName());
        try {
            Files.deleteIfExists(part);
            boolean whole = pairs(chunk, part);
            long lines;
            try (Stream<String> stream = Files.lines(part)) {
                lines = stream.count();
            }
            if (whole && lines > 1) {
                Files.move(part, out, StandardCopyOption.ATOMIC_MOVE);
                log(Level.INFO, "OK " + chunk.getFileName() + " rows=" + lines);
                return true;
            }
            Files.deleteIfExists(part);
            log(Level.WARNING, "FAIL " + chunk.getFileName() + " lines=" + lines);
        } catch (IOException | RuntimeException e) {
            log(Level.WARNING, "FAIL " + chunk.getFileName() + " " + e);
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                // left for the next run, which writes it again
            }
        }
        return false;
    }

    /**
     * Makes the writer of the pairs of one chunk; a test replaces it with one whose disk is full.
     *
     * @return a new writer
     */
    PairWriter newWriter() {
        return new PairWriter();
    }

    /**
     * Handles every page of a chunk: the language model cuts its sentences into bunsetsu, then writes the readings,
     * and the pairs are written to the file. These are the states of the workflow, in order; false is returned where
     * the workflow ends at its catch-all transition.
     *
     * <p>It sends two requests for each page, so its cost is the time of the model for them. A page whose step fails
     * is skipped.
     *
     * @param chunk the chunk file
     * @param part the temporary file that receives the pairs
     * @return true if the whole chunk was handled and the file was closed without an error; false if the chunk
     *     cannot be loaded, the output cannot be opened, a page cannot be read, or the pairs cannot be written
     */
    private boolean pairs(Path chunk, Path part) {
        VllmClient llm = new VllmClient(url, model);
        OcrPages pages = new OcrPages();
        PairWriter writer = newWriter();
        if (!pages.loadFile(chunk.toString()).isSuccess() || !writer.openOutput(part.toString()).isSuccess()) {
            writer.closeOutput();
            return false;
        }
        try {
            while (pages.nextPage().isSuccess()) {
                ActionResult text = pages.getPageText();
                if (!text.isSuccess()) {
                    return false;
                }
                ActionResult segmented = llm.segment(text.getResult());
                if (!segmented.isSuccess()) {
                    continue;  // step 1 failed: the page is skipped
                }
                ActionResult info = pages.getPageInfo();
                if (!info.isSuccess() || !writer.setPageInfo(info.getResult()).isSuccess()) {
                    return false;
                }
                ActionResult readings = llm.toHiragana(segmented.getResult());
                if (readings.isSuccess() && !writer.writePairs(readings.getResult()).isSuccess()) {
                    return false;  // the pairs could not be written (a full disk): the chunk is not saved
                }
                // step 2 failed: the page is skipped
            }
            return writer.closeOutput().isSuccess();  // the last bytes are written when the file is closed
        } finally {
            writer.closeOutput();
        }
    }
}
