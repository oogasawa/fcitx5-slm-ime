package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Convert extracted jawiki paragraphs (title<TAB>paragraph, from WikiTextExtractor)
 * into pipeline input chunk files that match the OCR tsv schema:
 *
 *     hiragana <TAB> kanji <TAB> page
 *
 * hiragana is left empty (the pipeline fills it); kanji holds the paragraph text;
 * page is a running page number. Each paragraph becomes one page; pagesPerChunk
 * paragraphs form one chunk file "wiki_<index>.tsv" in outputDir, so the existing
 * kkime workers can process Wikipedia exactly like OCR chunks.
 *
 * Usage: java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.WikiToChunks inputTsv outputDir ...
 *
 * Args: inputTsv outputDir [maxParagraphs=0(all)] [pagesPerChunk=30] [stride=1]
 *   stride>1 does deterministic every-Nth sampling (spread across the whole dump).
 */
public class WikiToChunks {

    private static final Logger LOG = Logger.getLogger(WikiToChunks.class.getName());

    /** The file name of chunk number {@code index}: wiki_0000000.tsv, wiki_0000001.tsv, ... */
    public static String chunkName(int index) {
        return String.format("wiki_%07d.tsv", index);
    }

    /**
     * Runs the tool; the class comment says what the arguments are.
     *
     * @param args the arguments of the tool
     * @throws Exception if a file cannot be read or written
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

    /** Split a paragraph into sentences at the Japanese full stop 。 (kept with each sentence). */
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
     * Writes one chunk file: the header, then one row per sentence; the paragraphs are the pages 1, 2, ... of the
     * chunk.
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
