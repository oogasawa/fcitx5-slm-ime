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

    /** The smallest share of the pieces of a sentence that its paragraph has when the sentence is from the article. */
    static final double MIN_SHARE = 0.2;
    /** The number of paragraphs in a chunk of the releases. */
    static final int PAGES_PER_CHUNK = 200;

    private static final Logger LOG = Logger.getLogger(AddWikiTitle.class.getName());
    private static final int PIECE = 3;

    /** The paragraphs of the chunks that the pairs name, by the number of the chunk. */
    private final Map<Integer, Paragraph[]> chunks;
    /** The number of paragraphs in a chunk. */
    private final int pagesPerChunk;

    private AddWikiTitle(Map<Integer, Paragraph[]> chunks, int pagesPerChunk) {
        this.pagesPerChunk = pagesPerChunk;
        this.chunks = chunks;
    }

    /** The number of the chunk that a source such as {@code wiki_0000005.tsv} names. */
    static int chunkOf(String source) {
        if (!source.matches("wiki_\\d{7}\\.tsv")) {
            throw new IllegalArgumentException("not a Wikipedia chunk: " + source);
        }
        return Integer.parseInt(source.substring(5, 12));
    }

    /** Whether a sentence is from a paragraph, also when the language model changed a part of it. */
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

    /** Whether a pair was left out of the training; the other columns of such a row can be broken. */
    private static boolean isSkipped(String[] columns) {
        return columns.length == 5 && columns[4].equals("skip");
    }

    /**
     * Runs the tool; the class comment says what the arguments are.
     *
     * @param args the arguments of the tool
     * @throws IOException if a file cannot be read or written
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

    /** The columns of a row of pairs; stops at a row of another form. */
    private static String[] columns(String line) {
        String[] c = line.split("\t", -1);
        boolean marked = c.length == 5 && (c[4].equals("skip") || c[4].isEmpty());
        if (c.length != 4 && !marked) {
            throw new IllegalArgumentException("unexpected columns: " + line);
        }
        return c;
    }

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

    /** Opens a file of pairs and reads its header. */
    private static BufferedReader open(Path pairs) throws IOException {
        BufferedReader in = Files.newBufferedReader(pairs);
        String header = in.readLine();
        if (header == null || !header.startsWith("hiragana\tkanji\tpage\tsource")) {
            in.close();
            throw new IllegalArgumentException("unexpected header in " + pairs + ": " + header);
        }
        return in;
    }

    /** Reads the paragraphs of the wanted chunks, counting the paragraphs as {@link WikiToChunks} does. */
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

    private Paragraph paragraphOf(String source, String page) {
        Paragraph[] chunk = chunks.get(chunkOf(source));
        int p = Integer.parseInt(page);
        if (chunk == null || p < 1 || p > pagesPerChunk || chunk[p - 1] == null) {
            throw new IllegalArgumentException("no paragraph for page " + page + " of " + source);
        }
        return chunk[p - 1];
    }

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

    /** What one output file has: its rows, the rows without a title among them, and the pairs left out. */
    private record Counts(long rows, long untitled, long skipped) {
    }

    /** A paragraph of an article. */
    private record Paragraph(String title, String text) {
    }
}
