package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Makes the published files of the training data: the pairs of a reading and a Wikipedia sentence, each with the title
 * of the article that the sentence is from.
 *
 * <p>The input pairs have the columns {@code hiragana}, {@code kanji}, {@code page} and {@code source}, and
 * {@code skip} in a fifth column when the pair was left out of the training. The output has the columns
 * {@code reading}, {@code text} and {@code title}, without the skipped pairs, in the order of the input.
 *
 * <p>{@link WikiToChunks} made the chunks, so page {@code p} of chunk {@code k} is paragraph {@code N * k + p} of the
 * articles file. The language model that wrote the readings also changed some sentences, and sometimes answered instead
 * of writing a reading. A sentence that shares less than {@link #MIN_SHARE} of its pieces of three characters with its
 * paragraph is not from the article: its title is left empty.
 *
 * <p>Usage: {@code java -cp corpus-VERSION-shaded.jar CLASS [--pages-per-chunk N] articles.tsv
 * (pairs.tsv output.tsv)...}. N is the number of paragraphs that {@link WikiToChunks} put in a chunk, {@value
 * #PAGES_PER_CHUNK} when it is not given.
 */
public final class AddWikiTitle {

    /**
     * The smallest share of the pieces of a sentence that its paragraph has when the sentence is from the article.
     *
     * <p>The unit is a fraction of the pieces (0 to 1). A larger value gives more sentences an empty title, because
     * sentences that the language model changed much are then judged not to be from the article; a smaller value
     * gives a title to more sentences that are not from it. Chosen by hand; no measurement is recorded.
     */
    static final double MIN_SHARE = 0.2;
    /**
     * The number of paragraphs in a chunk of the releases, used when {@code --pages-per-chunk} is not given.
     *
     * <p>The unit is paragraphs. It is the chunk size that {@code train_from_scratch.sh} and the {@code plan} module
     * use for {@link WikiToChunks}; it must equal the number that was used to make the chunks, or the pages name
     * other paragraphs. Why 200 was chosen: Chosen by hand; no measurement is recorded.
     */
    static final int PAGES_PER_CHUNK = 200;

    /** Logger of this class; it receives the number of chunks read and the counts of each output file. */
    private static final Logger LOG = Logger.getLogger(AddWikiTitle.class.getName());
    /**
     * The length in characters of the pieces into which a sentence is cut for the comparison with its paragraph.
     *
     * <p>A smaller value makes common pieces match by chance; a larger value makes one changed character spoil more
     * pieces. Chosen by hand; no measurement is recorded.
     */
    private static final int PIECE = 3;

    /** The paragraphs of the chunks that the pairs name, by the number of the chunk. */
    private final Map<Integer, Paragraph[]> chunks;
    /** The number of paragraphs in a chunk. */
    private final int pagesPerChunk;

    /**
     * Makes the tool from the paragraphs that were read.
     *
     * @param chunks the paragraphs of the wanted chunks, by the number of the chunk
     * @param pagesPerChunk the number of paragraphs in a chunk
     */
    private AddWikiTitle(Map<Integer, Paragraph[]> chunks, int pagesPerChunk) {
        this.pagesPerChunk = pagesPerChunk;
        this.chunks = chunks;
    }

    /**
     * Returns the number of the chunk that a source names.
     *
     * @param source the file name of a chunk, such as {@code wiki_0000005.tsv}, which names chunk 5
     * @return the number in the file name
     * @throws IllegalArgumentException if the name is not {@code wiki_} and seven digits and {@code .tsv}
     */
    static int chunkOf(String source) {
        if (!source.matches("wiki_\\d{7}\\.tsv")) {
            throw new IllegalArgumentException("not a Wikipedia chunk: " + source);
        }
        return Integer.parseInt(source.substring(5, 12));
    }

    /**
     * Tells whether a sentence is from a paragraph, also when the language model changed a part of it.
     *
     * <p>Both texts are compared without {@code |} and white space. The sentence is from the paragraph if the
     * paragraph contains it, or if at least {@link #MIN_SHARE} of the pieces of {@link #PIECE} characters of the
     * sentence are in the paragraph. A sentence shorter than one piece is from the paragraph only if the paragraph
     * contains it. The cost is the product of the two lengths at worst.
     *
     * @param sentence the sentence of a pair
     * @param paragraph the paragraph that the pair names
     * @return true if the sentence is from the paragraph
     */
    static boolean isFrom(String sentence, String paragraph) {
        String s = normalize(sentence);
        String p = normalize(paragraph);
        if (p.contains(s)) {
            return true;
        }
        int pieces = s.length() - PIECE + 1;
        if (pieces <= 0) {
            return false;
        }
        int found = 0;
        for (int i = 0; i < pieces; i++) {
            if (p.contains(s.substring(i, i + PIECE))) {
                found++;
            }
        }
        return found >= MIN_SHARE * pieces;
    }

    /**
     * Tells whether a pair was left out of the training; the other columns of such a row can be broken.
     *
     * @param columns the columns of a row of pairs
     * @return true if the row has five columns and the fifth is {@code skip}
     */
    private static boolean isSkipped(String[] columns) {
        return columns.length == 5 && columns[4].equals("skip");
    }

    /**
     * Reads the chunks that the pairs name and writes one output file for each file of pairs.
     *
     * <p>It reads all the pairs once to find the chunks, reads the articles file once to keep the paragraphs of
     * those chunks in memory, and then writes each output file. The counts of each output file are logged.
     *
     * @param args {@code [--pages-per-chunk N]}, then the articles file, then pairs of a pairs file and an output
     *     file; N must be at least 1 and at least one pair of files is needed
     * @throws IOException if a file cannot be read or written
     * @throws IllegalArgumentException if the arguments have another form, a header or a row of a pairs file is
     *     of another form, or a pair names a paragraph that does not exist
     * @throws NumberFormatException if N or a page is not a number
     */
    public static void main(String[] args) throws IOException {
        int pagesPerChunk = PAGES_PER_CHUNK;
        if (args.length >= 2 && args[0].equals("--pages-per-chunk")) {
            pagesPerChunk = Integer.parseInt(args[1]);
            args = Arrays.copyOfRange(args, 2, args.length);
        }
        if (pagesPerChunk < 1 || args.length < 3 || args.length % 2 == 0) {
            throw new IllegalArgumentException("arguments: [--pages-per-chunk N] articles.tsv (pairs.tsv output.tsv)...");
        }
        Set<Integer> wanted = new HashSet<>();
        for (int i = 1; i < args.length; i += 2) {
            collectChunks(Path.of(args[i]), wanted);
        }
        AddWikiTitle tool = new AddWikiTitle(readChunks(Path.of(args[0]), wanted, pagesPerChunk), pagesPerChunk);
        LOG.info("chunks read: " + tool.chunks.size());
        for (int i = 1; i < args.length; i += 2) {
            Counts counts = tool.write(Path.of(args[i]), Path.of(args[i + 1]));
            LOG.info(args[i + 1] + ": rows=" + counts.rows() + " without title=" + counts.untitled() + " skipped="
                    + counts.skipped());
        }
    }

    /**
     * Adds the numbers of the chunks that a file of pairs names to a set.
     *
     * @param pairs the pairs file, with its header
     * @param wanted the set that receives the chunk numbers; the skipped pairs add nothing
     * @throws IOException if the file cannot be read
     * @throws IllegalArgumentException if the header or a row is of another form
     */
    private static void collectChunks(Path pairs, Set<Integer> wanted) throws IOException {
        try (BufferedReader in = open(pairs)) {
            String line;
            while ((line = in.readLine()) != null) {
                String[] c = columns(line);
                if (!isSkipped(c)) {
                    wanted.add(chunkOf(c[3]));
                }
            }
        }
    }

    /**
     * Splits a row of pairs into its columns.
     *
     * @param line a row of four columns, or of five with {@code skip} or nothing in the fifth
     * @return the columns, empty columns included
     * @throws IllegalArgumentException if the row has another form
     */
    private static String[] columns(String line) {
        String[] c = line.split("\t", -1);
        boolean marked = c.length == 5 && (c[4].equals("skip") || c[4].isEmpty());
        if (c.length != 4 && !marked) {
            throw new IllegalArgumentException("unexpected columns: " + line);
        }
        return c;
    }

    /**
     * Removes {@code |} and white space from a text, so that the readings' bunsetsu marks do not matter.
     *
     * @param s the text
     * @return the text without those characters
     */
    private static String normalize(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '|' && !Character.isWhitespace(c) && !Character.isSpaceChar(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Opens a file of pairs and reads its header.
     *
     * @param pairs the pairs file
     * @return the reader, placed after the header; the caller closes it
     * @throws IOException if the file cannot be opened
     * @throws IllegalArgumentException if the file is empty or its header does not start with
     *     {@code hiragana}, {@code kanji}, {@code page}, {@code source} separated by tabs
     */
    private static BufferedReader open(Path pairs) throws IOException {
        BufferedReader in = Files.newBufferedReader(pairs);
        String header = in.readLine();
        if (header == null || !header.startsWith("hiragana\tkanji\tpage\tsource")) {
            in.close();
            throw new IllegalArgumentException("unexpected header in " + pairs + ": " + header);
        }
        return in;
    }

    /**
     * Reads the paragraphs of the wanted chunks, counting the paragraphs as {@link WikiToChunks} does.
     *
     * <p>A line without a tab, or with a blank paragraph, is not counted. The cost is one pass over the articles
     * file; only the wanted chunks are kept in memory.
     *
     * @param articles the articles file, {@code title TAB paragraph} on each line
     * @param wanted the numbers of the chunks to keep
     * @param pagesPerChunk the number of paragraphs in a chunk; at least 1
     * @return the paragraphs of the wanted chunks, by the number of the chunk; a chunk beyond the end of the file is
     *     missing, and the paragraphs missing at the end of the last chunk are null
     * @throws IOException if the file cannot be read
     */
    private static Map<Integer, Paragraph[]> readChunks(Path articles, Set<Integer> wanted, int pagesPerChunk)
            throws IOException {
        Map<Integer, Paragraph[]> chunks = new HashMap<>();
        int n = 0;
        try (BufferedReader in = Files.newBufferedReader(articles)) {
            String line;
            while ((line = in.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab < 0 || line.substring(tab + 1).isBlank()) {
                    continue;
                }
                int chunk = n / pagesPerChunk;
                if (wanted.contains(chunk)) {
                    chunks.computeIfAbsent(chunk, k -> new Paragraph[pagesPerChunk])[n % pagesPerChunk] =
                            new Paragraph(line.substring(0, tab), line.substring(tab + 1));
                }
                n++;
            }
        }
        return chunks;
    }

    /**
     * Returns the paragraph that a pair names.
     *
     * @param source the file name of the chunk, such as {@code wiki_0000005.tsv}
     * @param page the number of the paragraph in the chunk, starting at 1
     * @return the paragraph
     * @throws IllegalArgumentException if the chunk was not read or the page is outside it
     * @throws NumberFormatException if {@code page} is not a number
     */
    private Paragraph paragraphOf(String source, String page) {
        Paragraph[] chunk = chunks.get(chunkOf(source));
        int p = Integer.parseInt(page);
        if (chunk == null || p < 1 || p > pagesPerChunk || chunk[p - 1] == null) {
            throw new IllegalArgumentException("no paragraph for page " + page + " of " + source);
        }
        return chunk[p - 1];
    }

    /**
     * Writes the output file of one file of pairs.
     *
     * <p>The file is overwritten if it exists. It has a header {@code reading TAB text TAB title}, and a row for
     * each pair that is not skipped, with an empty title when the sentence is not from its paragraph.
     *
     * @param pairs the pairs file
     * @param output the output file
     * @return the counts of the rows
     * @throws IOException if a file cannot be read or written
     * @throws IllegalArgumentException if a row or the paragraph of a pair is of another form
     */
    private Counts write(Path pairs, Path output) throws IOException {
        long rows = 0;
        long untitled = 0;
        long skipped = 0;
        try (BufferedReader in = open(pairs); BufferedWriter out = Files.newBufferedWriter(output)) {
            out.write("reading\ttext\ttitle\n");
            String line;
            while ((line = in.readLine()) != null) {
                String[] c = columns(line);
                if (isSkipped(c)) {
                    skipped++;
                    continue;
                }
                Paragraph paragraph = paragraphOf(c[3], c[2]);
                boolean from = isFrom(c[1], paragraph.text());
                out.write(c[0] + "\t" + c[1] + "\t" + (from ? paragraph.title() : "") + "\n");
                rows++;
                untitled += from ? 0 : 1;
            }
        }
        return new Counts(rows, untitled, skipped);
    }

    /**
     * What one output file has: its rows, the rows without a title among them, and the pairs left out.
     *
     * @param rows the number of rows written
     * @param untitled the number of those rows that have an empty title
     * @param skipped the number of pairs that were left out
     */
    private record Counts(long rows, long untitled, long skipped) {
    }

    /**
     * A paragraph of an article.
     *
     * @param title the title of the article
     * @param text the text of the paragraph
     */
    private record Paragraph(String title, String text) {
    }
}
