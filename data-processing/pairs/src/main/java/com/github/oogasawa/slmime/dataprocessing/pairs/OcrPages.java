// Copied from plugin-kana-kanji of Turing-workflow-plugins (https://github.com/scivicslab/Turing-workflow-plugins),
// commit 5fabd30, the version that made the training pairs of the releases (Apache License 2.0, the same author).
// Only the package, ActionResult (now in this package) and the headers for our own GPU broker were changed.
package com.github.oogasawa.slmime.dataprocessing.pairs;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * A plain object that holds the pages of an OCR result and the reading position. Running it as an actor is the
 * business of whoever uses it; being an actor is not a property of this class. It reads OCR TSV files and gives the
 * page text one page at a time.
 *
 * <p>OCR TSV format: {@code hiragana TAB kanji TAB page} (the hiragana column is always empty). A file is loaded
 * with {@link #loadFile(String)}; {@link #nextPage()} then moves to each page in increasing page number, and
 * {@link #getPageText()} and {@link #getPageInfo()} describe the current page. Each of them returns an
 * {@link ActionResult} whose {@code success} is false when it cannot do what it is asked.
 *
 * <p>{@link ChunkMaker} uses it. It is not thread-safe: it keeps the loaded pages and the position, and one thread
 * must call it at a time (for example as an actor).
 */
public class OcrPages {

    /** Makes an empty object that has no file open and no page loaded. */
    public OcrPages() {
    }

    /** Logger of this class; it receives the number of pages loaded and each page advanced to. */
    private static final Logger logger = Logger.getLogger(OcrPages.class.getName());

    /** The file name, without the directory, of the file loaded last; empty before any load. */
    private String sourceFile = "";
    /** The page numbers of the loaded file, in increasing order. */
    private List<Integer> pageOrder = new ArrayList<>();
    /** The lines of each page of the loaded file, by page number. */
    private Map<Integer, List<String>> pages = new TreeMap<>();
    /** The index in {@link #pageOrder} of the current page; -1 before the first {@link #nextPage()}. */
    private int currentPageIndex = -1;
    /** The number of the current page; -1 if there is none. */
    private int currentPageNum = -1;

    /**
     * Returns metadata about the current page.
     *
     * @return success with the text {@code pageNum TAB sourceFile}; failure if no page is current
     */
    public ActionResult getPageInfo() {
        if (currentPageNum < 0) {
            return new ActionResult(false, "No page loaded");
        }
        return new ActionResult(true, currentPageNum + "\t" + sourceFile);
    }

    /**
     * Returns the OCR text of the current page, the fragments joined by newlines.
     *
     * @return success with the text; failure if no page is current (call {@link #nextPage()} first) or the page
     *     has no content
     */
    public ActionResult getPageText() {
        if (currentPageNum < 0) {
            return new ActionResult(false, "No page loaded. Call nextPage first.");
        }
        List<String> lines = pages.get(currentPageNum);
        if (lines == null || lines.isEmpty()) {
            return new ActionResult(false, "Page " + currentPageNum + " has no content");
        }
        String text = String.join("\n", lines);
        return new ActionResult(true, text);
    }

    /**
     * Loads an OCR TSV file and groups its kanji-column text by page number.
     *
     * <p>The earlier pages and the position are forgotten, even if the load fails. The first line is a header and is
     * skipped. A row with fewer than three columns, an empty kanji column, or a page that is not a number that fits
     * an {@code int} is skipped. The whole file is kept in memory.
     *
     * @param filePath the path of the TSV file; null or blank is a failure
     * @return success with the number of pages; failure if the path is missing or the file cannot be read
     */
    public ActionResult loadFile(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return new ActionResult(false, "File path is required");
        }
        Path path = Path.of(filePath);

        pages.clear();
        pageOrder.clear();
        currentPageIndex = -1;
        currentPageNum = -1;
        sourceFile = path.getFileName().toString();

        try (BufferedReader reader = Files.newBufferedReader(path)) {
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                if (first) { first = false; continue; } // skip header
                String[] cols = line.split("\t", -1);
                if (cols.length < 3) continue;
                String kanji = cols[1].strip();
                String pageStr = cols[2].strip();
                if (kanji.isEmpty() || !pageStr.matches("\\d+")) continue;
                int pageNum;
                try {
                    pageNum = Integer.parseInt(pageStr);
                } catch (NumberFormatException e) {
                    continue; // a page number too long for an int is not a page number
                }
                pages.computeIfAbsent(pageNum, k -> new ArrayList<>()).add(kanji);
            }
        } catch (IOException e) {
            return new ActionResult(false, "Failed to read file: " + e.getMessage());
        }

        pageOrder = new ArrayList<>(pages.keySet());
        logger.info("Loaded " + sourceFile + ": " + pageOrder.size() + " pages");
        return new ActionResult(true, "Loaded " + pageOrder.size() + " pages from " + sourceFile);
    }

    /**
     * Advances to the next page. Returns failure (false) when all pages are exhausted.
     * This causes the workflow to try the next row (e.g., transition to end state).
     *
     * @return success with the page number; failure when no page is left (the position then stays past the end)
     */
    public ActionResult nextPage() {
        currentPageIndex++;
        if (currentPageIndex >= pageOrder.size()) {
            return new ActionResult(false, "No more pages");
        }
        currentPageNum = pageOrder.get(currentPageIndex);
        int lineCount = pages.get(currentPageNum).size();
        logger.info("Advancing to page " + currentPageNum + " (" + lineCount + " lines)");
        return new ActionResult(true, "Page " + currentPageNum);
    }

}
