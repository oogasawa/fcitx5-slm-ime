// Copied from plugin-kana-kanji of Turing-workflow-plugins (https://github.com/scivicslab/Turing-workflow-plugins),
// commit 5fabd30, the version that made the training pairs of the releases (Apache License 2.0, the same author).
// Only the package, ActionResult (now in this package) and the headers for our own GPU broker were changed.
package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * A plain object that holds the output file of the pairs and their count. Running it as an actor is the business of
 * whoever uses it; being an actor is not a property of this class. It validates LLM output and writes kana-kanji pairs
 * to a TSV file.
 *
 * <p>Supported actions:</p>
 * <ul>
 *   <li>{@code openOutput} - Open output TSV file and write header</li>
 *   <li>{@code checkHiragana} - Validate that hiragana column contains hiragana; fails if not</li>
 *   <li>{@code writePairs} - Write validated pairs to output (with page/source metadata)</li>
 *   <li>{@code closeOutput} - Flush and close output file</li>
 * </ul>
 *
 * <p>{@link ChunkMaker} makes one for each chunk. It is not thread-safe: it keeps the open file and the page
 * information, and one thread must call it at a time. The output file has the columns {@code hiragana},
 * {@code kanji}, {@code page} and {@code source}; for example, the line {@code とうきょう TAB 東京} written for
 * page 3 of {@code wiki_0000001.tsv} becomes {@code とうきょう TAB 東京 TAB 3 TAB wiki_0000001.tsv}.
 */
public class PairWriter {

    /** Makes an empty object that has no file open and no page loaded. */
    public PairWriter() {
    }

    /** Logger of this class; it receives the results of the checks and the counts of the pairs written. */
    private static final Logger logger = Logger.getLogger(PairWriter.class.getName());

    /** The open output file, or null when none is open. */
    private BufferedWriter writer = null;
    /** The page number that is written in the page column of the pairs. */
    private String currentPage = "";
    /** The source file name that is written in the source column of the pairs. */
    private String currentSource = "";
    /** The number of pairs written since this object was made. */
    private int totalPairs = 0;

    /**
     * Validates that the LLM response has proper tab-separated format and that the hiragana column actually
     * contains hiragana characters.
     *
     * <p>Only lines that have a tab are looked at, and of those only the lines whose kanji column has a Japanese
     * character need a reading; lines of plain ASCII, such as formulas, need none. It fails only when every such
     * line lacks hiragana; a few lines without hiragana are accepted.
     *
     * @param response the text the LLM returned; null is the same as empty
     * @return success with the count of the lines that have a tab; failure if the response is blank, has no line
     *     with a tab, or none of its Japanese lines has hiragana in the left column
     */
    public ActionResult checkHiragana(String response) {
        String text = response == null ? "" : response;
        if (text.isBlank()) {
            return new ActionResult(false, "Empty response");
        }
        List<String> lines = text.lines()
                .map(String::strip)
                .filter(l -> !l.isEmpty() && l.contains("\t"))
                .toList();

        if (lines.isEmpty()) {
            return new ActionResult(false, "No tab-separated lines found");
        }

        // Only require hiragana on lines whose kanji column contains Japanese characters.
        // Lines with purely ASCII/numeric content (formulas, English terms) need no reading.
        int japaneseLines = 0;
        int missingHiragana = 0;
        for (String line : lines) {
            String[] parts = line.split("\t", 2);
            String kanji = parts.length > 1 ? parts[1] : parts[0];
            if (containsJapanese(kanji)) {
                japaneseLines++;
                if (!containsHiragana(parts[0])) {
                    missingHiragana++;
                }
            }
        }

        if (japaneseLines > 0 && missingHiragana == japaneseLines) {
            // Every Japanese line is missing hiragana — LLM failed to produce readings
            logger.warning("Hiragana check failed: 0/" + japaneseLines + " Japanese lines have hiragana");
            return new ActionResult(false, "No hiragana readings produced for " + japaneseLines + " Japanese lines");
        }

        logger.info("Hiragana check passed: " + (japaneseLines - missingHiragana) + "/" + japaneseLines
                + " Japanese lines have hiragana, " + lines.size() + " total lines");
        return new ActionResult(true, String.valueOf(lines.size()));
    }

    /**
     * Closes the output file.
     *
     * @return success, also when no file is open; failure if closing fails
     */
    public ActionResult closeOutput() {
        if (writer == null) {
            return new ActionResult(true, "Output already closed");
        }
        try {
            writer.close();
            writer = null;
            return new ActionResult(true, "Output closed. Total pairs written: " + totalPairs);
        } catch (IOException e) {
            return new ActionResult(false, "Close failed: " + e.getMessage());
        }
    }

    /**
     * Tells whether a text has a hiragana.
     *
     * @param text the text
     * @return true if some character is in U+3041 to U+3096
     */
    private static boolean containsHiragana(String text) {
        for (char c : text.toCharArray()) {
            if (c >= '\u3041' && c <= '\u3096') return true;
        }
        return false;
    }

    /**
     * Tells whether a text has a hiragana, a katakana or a kanji.
     *
     * @param text the text
     * @return true if some character is hiragana, katakana, or a CJK ideograph (basic block or extension A)
     */
    private static boolean containsJapanese(String text) {
        for (char c : text.toCharArray()) {
            if ((c >= '\u3041' && c <= '\u3096')
                    || (c >= '\u30A1' && c <= '\u30F6')
                    || (c >= '\u4E00' && c <= '\u9FFF')
                    || (c >= '\u3400' && c <= '\u4DBF')) {
                return true;
            }
        }
        return false;
    }

    /**
     * Opens the output TSV file. Appends if the file exists, creates it if not. Writes the header row on creation.
     *
     * <p>A file that is already open is closed first.
     *
     * @param filePath the path of the output file; null or blank is a failure
     * @return success; failure if the path is missing or the file cannot be opened or written
     */
    public ActionResult openOutput(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return new ActionResult(false, "Output file path is required");
        }
        closeOutput();
        Path path = Path.of(filePath);
        boolean exists = Files.exists(path);
        try {
            writer = Files.newBufferedWriter(path,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            if (!exists) {
                writer.write("hiragana\tkanji\tpage\tsource\n");
                writer.flush();
            }
            return new ActionResult(true, "Output opened: " + filePath);
        } catch (IOException e) {
            return new ActionResult(false, "Failed to open output: " + e.getMessage());
        }
    }

    /**
     * Sets the page metadata (page number and source file name) for the later {@link #writePairs(String)} calls.
     *
     * @param pageInfo the page number, a tab and the source file name; without a tab the whole text is the page
     *     number and the source is empty
     * @return success; failure if the text is null or blank
     */
    public ActionResult setPageInfo(String pageInfo) {
        String info = pageInfo == null ? "" : pageInfo;
        if (info.isBlank()) {
            return new ActionResult(false, "Page info is required");
        }
        String[] parts = info.split("\t", 2);
        if (parts.length == 2) {
            currentPage = parts[0];
            currentSource = parts[1];
        } else {
            currentPage = info;
            currentSource = "";
        }
        return new ActionResult(true, "Page info set: page=" + currentPage + " source=" + currentSource);
    }

    /**
     * Writes the tab-separated pairs of the LLM response to the output file and flushes it.
     *
     * <p>Each line with a tab is written with the page and source columns of {@link #setPageInfo(String)} added;
     * lines without a tab are skipped.
     *
     * @param response the text the LLM returned
     * @return success with the number of pairs written; failure if no file is open, the response is blank, or a
     *     write fails (pairs written before the failure stay in the file but are not counted)
     */
    public ActionResult writePairs(String response) {
        if (writer == null) {
            return new ActionResult(false, "Output not open. Call openOutput first.");
        }
        String text = response == null ? "" : response.trim();
        if (text.isBlank()) {
            return new ActionResult(false, "Empty response");
        }

        List<String> written = new ArrayList<>();
        for (String line : text.lines().map(String::strip).filter(l -> !l.isEmpty()).toList()) {
            if (!line.contains("\t")) continue;
            String[] parts = line.split("\t", 2);
            try {
                writer.write(parts[0] + "\t" + parts[1] + "\t" + currentPage + "\t" + currentSource + "\n");
                written.add(line);
            } catch (IOException e) {
                return new ActionResult(false, "Write failed: " + e.getMessage());
            }
        }

        try {
            writer.flush();
        } catch (IOException e) {
            return new ActionResult(false, "Flush failed: " + e.getMessage());
        }

        totalPairs += written.size();
        logger.info("Wrote " + written.size() + " pairs (total: " + totalPairs + ")");
        return new ActionResult(true, String.valueOf(written.size()));
    }

}
