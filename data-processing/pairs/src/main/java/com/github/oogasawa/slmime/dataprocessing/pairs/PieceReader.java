package com.github.oogasawa.slmime.dataprocessing.pairs;

import com.scivicslab.pojoactor.core.ActorRef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Has a language model read the text of one piece of a benchmark after another, with its own connection to the
 * model. A piece is a file of rows {@code reading TAB text TAB page TAB source} under a header; the model gets the
 * text, cut into bunsetsu with {@code |}, and writes a reading with the marks at the same places. The piece that
 * comes out has the rows of the piece in the same order, with the reading of the model in the first column; a row
 * the model did not read acceptably has an empty reading.
 *
 * <p>{@link ReadKanji} makes one reader for each worker and runs it as an actor, so one thread calls a reader at a
 * time; the readers share only the {@link ChunkList}. For example, for the piece {@code part_00003.tsv} a reader
 * writes {@code part_00003_pairs.tsv.w2.tmp} and renames it to {@code part_00003_pairs.tsv} when every row is there.
 */
public class PieceReader {

    /** Logger of this class; every message carries the {@link #tag} of the reader. */
    private static final Logger LOG = Logger.getLogger(PieceReader.class.getName());

    /**
     * The number of pieces that fail in a row after which a reader gives up, because the server is not answering.
     *
     * <p>The unit is pieces. The same value as that of {@link ChunkMaker}, for the same reason.
     */
    private static final int GIVE_UP_AFTER = 3;

    /** The client of the model; it asks the readings. */
    private final VllmClient llm;
    /** Gives the output file of a piece. */
    private final Function<Path, Path> outOf;
    /** The name of this reader, used in the names of the temporary files and in the log. */
    private final String tag;

    /**
     * Makes a reader.
     *
     * @param llm the client of the model
     * @param outOf gives the output file of a piece
     * @param tag the name of this reader; it must differ from the tags of the other readers, because it is part of
     *     the name of the temporary file
     */
    public PieceReader(VllmClient llm, Function<Path, Path> outOf, String tag) {
        this.llm = llm;
        this.outOf = outOf;
        this.tag = tag;
    }

    /**
     * Takes pieces from the list until it is empty, or until {@link #GIVE_UP_AFTER} pieces in a row failed.
     *
     * @param pieces the list to take pieces from; the other readers take from it too
     * @return the number of pieces this reader made
     */
    public int drain(ActorRef<ChunkList> pieces) {
        int made = 0;
        int failedInARow = 0;
        while (failedInARow < GIVE_UP_AFTER) {
            Optional<Path> next = pieces.ask(ChunkList::next).join();
            if (next.isEmpty()) {
                break;
            }
            if (read(next.get())) {
                made++;
                failedInARow = 0;
            } else {
                failedInARow++;
            }
        }
        if (failedInARow >= GIVE_UP_AFTER) {
            log(Level.WARNING, "abort: " + GIVE_UP_AFTER + " pieces in a row failed");
        }
        return made;
    }

    /**
     * Reads one piece and writes its output file.
     *
     * <p>The output is written to a temporary file next to the output file and renamed only when it has a row for
     * every row of the piece; otherwise nothing is left, and the piece is read again in the next run.
     *
     * @param piece the piece
     * @return true if the output file was made
     */
    public boolean read(Path piece) {
        Path out = outOf.apply(piece);
        Path part = out.resolveSibling(out.getFileName() + "." + tag + ".tmp");
        try {
            List<String> lines = Files.readAllLines(piece, StandardCharsets.UTF_8);
            String header = lines.get(0);
            List<String[]> rows = new ArrayList<>();
            StringBuilder texts = new StringBuilder();
            for (String line : lines.subList(1, lines.size())) {
                String[] columns = line.split("\t", -1);
                rows.add(columns);
                texts.append(columns[1]).append('\n');
            }
            ActionResult answer = llm.toHiragana(texts.toString());
            if (!answer.isSuccess()) {
                log(Level.WARNING, "FAIL " + piece.getFileName() + " " + answer.getResult());
                return false;
            }
            List<String> readings = answer.getResult().lines().toList();
            if (readings.size() != rows.size()) {
                log(Level.WARNING, "FAIL " + piece.getFileName() + " rows=" + rows.size() + " answers="
                        + readings.size());
                return false;
            }
            List<String> output = new ArrayList<>();
            output.add(header);
            int empty = 0;
            for (int i = 0; i < rows.size(); i++) {
                String reading = readingOf(readings.get(i));
                if (reading.isEmpty()) {
                    empty++;
                }
                String[] columns = rows.get(i);
                output.add(reading + "\t" + columns[1] + "\t" + columns[2] + "\t" + columns[3]);
            }
            Files.write(part, output, StandardCharsets.UTF_8);
            Files.move(part, out, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            log(Level.INFO, "OK " + piece.getFileName() + " rows=" + rows.size() + " empty=" + empty);
            return true;
        } catch (IOException | RuntimeException e) {
            log(Level.WARNING, "FAIL " + piece.getFileName() + " " + e);
            try {
                Files.deleteIfExists(part);
            } catch (IOException ignored) {
                // left for the next run, which writes it again
            }
            return false;
        }
    }

    /**
     * Takes the reading out of a line of {@link VllmClient#toHiragana}.
     *
     * @param line {@code reading TAB text}, or {@code TAB text} when the model did not read the text acceptably
     * @return the reading; empty when there is none
     */
    static String readingOf(String line) {
        int tab = line.indexOf('\t');
        return tab < 0 ? "" : line.substring(0, tab);
    }

    /**
     * Writes a message to the log with the tag of this reader.
     *
     * @param level the level of the message
     * @param message the message
     */
    private void log(Level level, String message) {
        LOG.log(level, "[{0}] {1}", new Object[] {tag, message});
    }
}
