package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Makes a file of the published training data ({@code reading}, {@code text}, {@code title}) from a file of
 * dictionary-fixed bunsetsu data ({@code hiragana}, {@code kanji}, {@code page}, {@code source} and an optional
 * {@code skip}), the way the files of 2026-12-24 ({@code wikipedia-5M_*.tsv}) were made.
 *
 * <ul>
 * <li>A row with {@code skip} in a column after the fourth is left out; the other rows are written in their order,
 * duplicates included. {@code reading} is {@code hiragana} and {@code text} is {@code kanji}, both with {@code |}.</li>
 * <li>{@code title} is the first column of line {@code 200 k + p} (counted from 1) of {@code jawiki_text.tsv}, for
 * the chunk {@code wiki_k.tsv} and the page {@code p} of the row: the chunks have 200 paragraphs each.</li>
 * <li>{@code title} is empty if the sentence does not come from that paragraph: if, after NFKC and without white
 * space, the sentence is not a part of the paragraph and the longest part that they share is shorter than
 * {@link #SHARED_PART} of the sentence. These are mostly answers of the language model instead of a reading.</li>
 * </ul>
 *
 * <p>The old program was not kept; the rule was found again on {@code strategy1-valid.tsv}, where it gives the same
 * 42,487 rows with the same readings and texts as {@code wikipedia-5M_validation.tsv}, the same titles for all rows
 * but the 2 that have an empty title there; see {@link #SHARED_PART}.
 *
 * <p>It reads both files once, from the beginning to the end, and stops if the rows go back in {@code jawiki_text.tsv}.
 * It writes to a temporary file that it renames at the end, only if the checks pass. One thread; no state is shared.
 */
public final class PublishedPairs {

    /**
     * The share of the sentence below which the longest shared part makes the title empty. Chosen on
     * {@code strategy1-valid.tsv}: it gives 86 of the 88 empty titles of {@code wikipedia-5M_validation.tsv} and no
     * other, the fewest differences of any threshold. The two others have shares 0.25 and 0.4, and two rows with a
     * title there have 0.244, so no threshold gives all.
     */
    static final double SHARED_PART = 0.24;

    /**
     * The shares of empty titles between which a result is accepted. The file of 2026-12-24 has 0.10 %; the upper
     * bound is chosen by hand, five times above it. The lower bound was five times below it at first; the files of
     * wikipedia-29M have 0.014 % (train) and 0.012 % (validation), because the readings of Gemma 4 31B have fewer
     * answers that are not a sentence of the article than those of 26B. It is now 0.005 %, a quarter of that.
     */
    static final double MIN_EMPTY = 0.00005;

    /** See {@link #MIN_EMPTY}. */
    static final double MAX_EMPTY = 0.005;

    /** The number of paragraphs of a chunk of {@code jawiki_text.tsv}. */
    private static final int CHUNK_PARAGRAPHS = 200;

    /** The name of a chunk in the {@code source} column. */
    private static final Pattern CHUNK = Pattern.compile("wiki_(\\d+)\\.tsv");

    /** White space, as Python's {@code \s} with Unicode strings. */
    private static final Pattern SPACE = Pattern.compile("(?U)\\s+");

    private static final Logger LOG = Logger.getLogger(PublishedPairs.class.getName());

    /** The counts of a written file. */
    public record Written(long rows, long skipped, long emptyTitles) {
    }

    /** Not instantiable: static methods only. */
    private PublishedPairs() {
    }

    /**
     * Writes one file: {@code PublishedPairs BUNSETSU JAWIKI_TEXT TEST_A OUT}.
     *
     * @param args the dictionary-fixed bunsetsu file, {@code jawiki_text.tsv}, a file of the published test data
     *             whose sentences may not be in the output, and the file to write
     * @throws IOException if a file cannot be read or written
     */
    public static void main(String[] args) throws IOException {
        if (args.length != 4) {
            LOG.severe("usage: PublishedPairs BUNSETSU JAWIKI_TEXT TEST_A OUT");
            System.exit(2);
        }
        Written written = write(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), Path.of(args[3]));
        LOG.info(() -> args[3] + ": " + written.rows() + " rows, " + written.skipped() + " skip rows left out, "
                + written.emptyTitles() + " empty titles");
    }

    /**
     * Writes the published file of a bunsetsu file; see the class.
     *
     * @param bunsetsu the dictionary-fixed bunsetsu file, with a heading line
     * @param jawiki   {@code jawiki_text.tsv}: one line {@code title TAB paragraph} per paragraph
     * @param testA    a published file ({@code reading text title}, with a heading line) whose sentences may not be
     *                 in the output
     * @param out      the file to write
     * @return the counts
     * @throws IOException           if a file cannot be read or written
     * @throws IllegalStateException if a row names no chunk, the rows go back in {@code jawiki_text.tsv}, a sentence
     *                               of {@code testA} is in the output, or the share of empty titles is not between
     *                               {@link #MIN_EMPTY} and {@link #MAX_EMPTY}; {@code out} is not written then
     */
    public static Written write(Path bunsetsu, Path jawiki, Path testA, Path out) throws IOException {
        return write(bunsetsu, jawiki, testA, out, MIN_EMPTY, MAX_EMPTY);
    }

    /**
     * Writes the published file of a bunsetsu file, with other bounds of the share of empty titles.
     *
     * @param bunsetsu the dictionary-fixed bunsetsu file
     * @param jawiki   {@code jawiki_text.tsv}
     * @param testA    the published file whose sentences may not be in the output
     * @param out      the file to write
     * @param minEmpty the smallest share of empty titles accepted
     * @param maxEmpty the largest share of empty titles accepted
     * @return the counts
     * @throws IOException if a file cannot be read or written
     */
    static Written write(Path bunsetsu, Path jawiki, Path testA, Path out, double minEmpty, double maxEmpty)
            throws IOException {
        Set<String> test = testSentences(testA);
        Path temporary = out.resolveSibling(out.getFileName() + ".part");
        try {
            Written written = writeTemporary(bunsetsu, jawiki, test, testA, temporary, minEmpty, maxEmpty);
            Files.move(temporary, out, StandardCopyOption.REPLACE_EXISTING);
            return written;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Writes the rows to {@code temporary} and checks them; see {@link #write(Path, Path, Path, Path)}. */
    private static Written writeTemporary(Path bunsetsu, Path jawiki, Set<String> test, Path testA, Path temporary,
            double minEmpty, double maxEmpty) throws IOException {
        long rows = 0;
        long skipped = 0;
        long empty = 0;
        try (BufferedReader in = Files.newBufferedReader(bunsetsu, StandardCharsets.UTF_8);
                BufferedReader paragraphs = Files.newBufferedReader(jawiki, StandardCharsets.UTF_8);
                BufferedWriter writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
            writer.write("reading\ttext\ttitle\n");
            in.readLine();
            long position = 0;
            String[] paragraph = null;
            String normalized = null;
            String line;
            while ((line = in.readLine()) != null) {
                String[] columns = line.split("\t", -1);
                if (isSkip(columns)) {
                    skipped++;
                    continue;
                }
                Matcher chunk = CHUNK.matcher(columns[3]);
                if (!chunk.matches()) {
                    throw new IllegalStateException("no chunk in the source column: " + line);
                }
                long wanted = CHUNK_PARAGRAPHS * Long.parseLong(chunk.group(1)) + Long.parseLong(columns[2]);
                if (wanted < position) {
                    throw new IllegalStateException("the rows go back in " + jawiki + ", to line " + wanted
                            + " after line " + position + ": " + line);
                }
                while (position < wanted) {
                    String next = paragraphs.readLine();
                    position++;
                    if (next == null) {
                        paragraph = null;
                        break;
                    }
                    if (position == wanted) {
                        paragraph = next.split("\t", 2);
                        normalized = paragraph.length == 2 ? normalize(paragraph[1]) : "";
                    }
                }
                String sentence = columns[1].replace("|", "");
                if (test.contains(sentence)) {
                    throw new IllegalStateException("a sentence of " + testA + " is in the output: " + sentence);
                }
                String title = paragraph != null && fromParagraph(normalize(sentence), normalized) ? paragraph[0]
                        : "";
                if (title.isEmpty()) {
                    empty++;
                }
                writer.write(columns[0]);
                writer.write('\t');
                writer.write(columns[1]);
                writer.write('\t');
                writer.write(title);
                writer.write('\n');
                rows++;
            }
        }
        double share = rows == 0 ? 0 : (double) empty / rows;
        if (share < minEmpty || share > maxEmpty) {
            throw new IllegalStateException(String.format("%d of %d rows (%.3f %%) have no title, not between"
                    + " %.2f %% and %.2f %%", empty, rows, 100 * share, 100 * minEmpty, 100 * maxEmpty));
        }
        return new Written(rows, skipped, empty);
    }

    /**
     * Returns whether a row is marked {@code skip} in a column after the fourth.
     *
     * @param columns the columns of the row
     * @return true if it is
     */
    static boolean isSkip(String[] columns) {
        for (int i = 4; i < columns.length; i++) {
            if (columns[i].equals("skip")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns whether a sentence comes from a paragraph: it is a part of it, or they share a part of at least
     * {@link #SHARED_PART} of the sentence. Both are normalized with {@link #normalize}.
     *
     * @param sentence  the sentence
     * @param paragraph the paragraph
     * @return true if it does
     */
    static boolean fromParagraph(String sentence, String paragraph) {
        if (paragraph.contains(sentence)) {
            return true;
        }
        return longestSharedPart(sentence, paragraph) >= SHARED_PART * Math.max(1, sentence.length());
    }

    /**
     * Returns the length of the longest part of a sentence that is also a part of a paragraph.
     *
     * @param sentence  the sentence
     * @param paragraph the paragraph
     * @return the length in chars
     */
    static int longestSharedPart(String sentence, String paragraph) {
        int best = 0;
        for (int i = 0; i + best < sentence.length(); i++) {
            int j = i + best + 1;
            while (j <= sentence.length() && paragraph.contains(sentence.substring(i, j))) {
                best = j - i;
                j++;
            }
        }
        return best;
    }

    /**
     * Returns a text in NFKC, without white space.
     *
     * @param text the text
     * @return the normalized text
     */
    static String normalize(String text) {
        return SPACE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
    }

    /**
     * Returns the sentences of a published file: its {@code text} column without {@code |}.
     *
     * @param file the file, with a heading line
     * @return the sentences
     */
    private static Set<String> testSentences(Path file) {
        Set<String> sentences = new HashSet<>();
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            reader.readLine();
            String line;
            while ((line = reader.readLine()) != null) {
                String[] columns = line.split("\t", -1);
                if (columns.length >= 2) {
                    sentences.add(columns[1].replace("|", ""));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (sentences.isEmpty()) {
            throw new IllegalStateException("no sentences in " + file);
        }
        return sentences;
    }
}
