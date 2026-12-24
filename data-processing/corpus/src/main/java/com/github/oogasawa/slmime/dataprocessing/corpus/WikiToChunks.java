package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Cuts the paragraphs that {@link WikiTextExtractor} wrote into chunk files in the schema of the OCR files, so that
 * the programs that make pairs ({@code MakePairs} of the module pairs, and the workers of the images) read Wikipedia
 * as they read OCR text. It is a command-line tool; {@link AddWikiTitle} depends on how it counts the paragraphs.
 *
 * <p>The input has the lines {@code title TAB paragraph}. A chunk file has the header
 * {@code hiragana TAB kanji TAB page} and one row per sentence: {@code hiragana} is empty (the later steps fill it),
 * {@code kanji} is the sentence, and {@code page} is the number of the paragraph in the chunk, from 1. A paragraph is
 * cut into sentences at the full stop {@code 。} so that no line is huge. For {@code pagesPerChunk} paragraphs
 * a file {@code wiki_NNNNNNN.tsv} (see {@link #chunkName(int)}) is written to the output directory.
 *
 * <p>Usage: {@code java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks inputTsv outputDir [maxParagraphs] [pagesPerChunk] [stride]}
 * with the defaults 0 (all), 30 and 1; see {@link #main(String[])}.
 */
public class WikiToChunks {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public WikiToChunks() {
    }

    /** Logger of this class; it receives the counts at the end of a run. */
    private static final Logger LOG = Logger.getLogger(WikiToChunks.class.getName());

    /**
     * Returns the file name of a chunk.
     *
     * @param index the number of the chunk, from 0
     * @return {@code wiki_} and the index in 7 digits, then {@code .tsv}, such as {@code wiki_0000001.tsv}; an index
     *         of more than 7 digits gives a longer name
     */
    public static String chunkName(int index) {
        return String.format("wiki_%07d.tsv", index);
    }

    /**
     * Writes the chunk files of the paragraphs in a file, and logs the number of chunks and paragraphs.
     *
     * <p>A line without a tab, and a line whose paragraph is blank, is not counted. Of the counted paragraphs, every
     * {@code stride}-th one is taken, from the first, so that the sample is spread over the whole dump; the program
     * stops reading when it has taken {@code maxParagraphs}. The last chunk may have fewer paragraphs than the others.
     * Chunk files of an earlier run with the same names are overwritten.
     *
     * @param a {@code a[0]} is the input file, UTF-8, of lines {@code title TAB paragraph}; {@code a[1]} is the
     *          output directory, which is made when it is missing; the optional {@code a[2]} is the largest number of
     *          paragraphs to take, 0 (the default) for all; the optional {@code a[3]} is the number of paragraphs in a
     *          chunk, 30 by default, which must be at least 1 (with 0 the chunk is never full, so all the paragraphs
     *          go to one file); the optional {@code a[4]} is the stride, 1 by default, and at least 1
     * @throws Exception if {@code a} has fewer than two elements, a number cannot be read, the stride is below 1, or a
     *                   file cannot be read or written, or {@code a[3]} is negative
     */
    public static void main(String[] a) throws Exception {
        String input = a[0], outDir = a[1];
        long maxPara = a.length > 2 ? Long.parseLong(a[2]) : 0;   // 0 = all
        int perChunk = a.length > 3 ? Integer.parseInt(a[3]) : 30;
        int stride   = a.length > 4 ? Integer.parseInt(a[4]) : 1;
        if (stride < 1) {
            throw new IllegalArgumentException("stride must be at least 1: " + stride);
        }
        Files.createDirectories(Paths.get(outDir));

        long seen = 0, taken = 0;
        int chunkIdx = 0;
        try (BufferedReader br = Files.newBufferedReader(Paths.get(input))) {
            List<String> chunk = new ArrayList<>(perChunk);
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab < 0) continue;
                String para = line.substring(tab + 1).strip();
                if (para.isEmpty()) continue;
                if ((seen++ % stride) != 0) continue;                // stride sampling
                if (maxPara > 0 && taken >= maxPara) break;

                chunk.add(para);
                taken++;
                if (chunk.size() == perChunk) {
                    writeChunk(Paths.get(outDir, chunkName(chunkIdx++)), chunk);
                    chunk.clear();
                }
            }
            if (!chunk.isEmpty()) writeChunk(Paths.get(outDir, chunkName(chunkIdx++)), chunk);
        }
        LOG.info("chunks=" + chunkIdx + " paragraphs_written=" + taken
            + " (scanned=" + seen + ", stride=" + stride + ", pagesPerChunk=" + perChunk + ")");
    }

    /**
     * Cuts a paragraph into sentences at the Japanese full stop {@code 。}.
     *
     * @param p the paragraph
     * @return the sentences in order, each stripped of the white space around it and keeping its full stop; text after
     *         the last full stop is the last sentence; empty when {@code p} is blank
     */
    static List<String> splitSentences(String p) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < p.length(); i++) {
            if (p.charAt(i) == '。') {
                String s = p.substring(start, i + 1).strip();
                if (!s.isEmpty()) out.add(s);
                start = i + 1;
            }
        }
        if (start < p.length()) {
            String s = p.substring(start).strip();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    /**
     * Writes one chunk file: the header, then one row per sentence of every paragraph. The paragraphs are the pages
     * 1, 2, ... of the chunk, and the rows of a paragraph share its page number. A file that exists is overwritten.
     *
     * @param file       the chunk file to write, UTF-8
     * @param paragraphs the paragraphs of the chunk, in order
     * @throws IOException if the file cannot be written
     */
    public static void writeChunk(Path file, List<String> paragraphs) throws IOException {
        try (PrintStream out = new PrintStream(new BufferedOutputStream(Files.newOutputStream(file)), false, "UTF-8")) {
            out.println("hiragana\tkanji\tpage");
            int page = 0;
            for (String para : paragraphs) {
                page++;
                // Split the paragraph into sentences at 。 so no single line is huge;
                // each sentence becomes one row, all rows of a paragraph share one page.
                for (String sentence : splitSentences(para)) {
                    out.print('\t');                // empty hiragana column
                    out.print(sentence);
                    out.print('\t');
                    out.println(page);
                }
            }
            if (out.checkError()) throw new IOException("failed to write " + file);
        }
    }
}
