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
 */
public class ChunkMaker {

    private static final Logger LOG = Logger.getLogger(ChunkMaker.class.getName());

    private static final int GIVE_UP_AFTER = 3;  // failures in a row: the server is not answering

    private final String url;
    private final String model;
    private final Function<Path, Path> pairsOf;
    private final String tag;

    /** A maker that writes the pairs of a chunk to {@code pairsOf.apply(chunk)}. */
    public ChunkMaker(String url, String model, Function<Path, Path> pairsOf, String tag) {
        this.url = url;
        this.model = model;
        this.pairsOf = pairsOf;
        this.tag = tag;
    }

    /** Takes chunks from the list until it is empty, or until three chunks in a row failed; the chunks it made. */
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

    private void log(Level level, String message) {
        LOG.log(level, "[{0}] {1}", new Object[] {tag, message});
    }

    /** The pairs of one chunk; false when none were made. */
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

    /** The writer of the pairs of one chunk; a test replaces it with one whose disk is full. */
    PairWriter newWriter() {
        return new PairWriter();
    }

    // The workflow's states, in order. False where the workflow ends at its catch-all transition.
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
