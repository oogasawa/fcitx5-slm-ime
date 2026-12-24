package com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata;

import com.github.oogasawa.slmime.dataprocessing.prod.PyRandom;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Java version of {@code prep/build_dataset_g.py} (with the {@code SEP_CHAR} of
 * {@code data-processing/src/main/python/model/tokenizer.py}).
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.prod.BuildContextDataOp} calls {@link #build} and
 * {@link #buildSplit}; the helpers use {@link com.github.oogasawa.slmime.dataprocessing.prod.PyRandom} so that the
 * random choices equal those of Python. It reads {@code *_pairs.tsv} files (reading and kanji text with {@code |}
 * between bunsetsu) and writes {@code train.tsv}, {@code valid.tsv} and {@code test.tsv} with the rows
 * {@code text before the cursor, SEP_CHAR, reading <TAB> kanji}. All methods are static and keep no state, so they
 * can be used from several threads on different files.
 */
public final class ContextDataBuilder {
    /** The character the tokenizer reads as the [SEP] token. */
    public static final String SEP_CHAR = "\u001f";

    /** The names of the three splits, in the order of their index. */
    private static final String[] SPLITS = {"train", "valid", "test"};

    /** Not used; the class only has static methods. */
    private ContextDataBuilder() { }

    /**
     * The {@code main()} of the Python program, without the argument parsing: writes {@code train.tsv},
     * {@code valid.tsv} and {@code test.tsv} from the {@code *_pairs.tsv} files of a directory.
     *
     * @param pairsDir the directory of the {@code *_pairs.tsv} files
     * @param outDir   the directory to write the three split files to
     * @param o        the options
     * @param stdout   where the counts are printed
     * @throws IOException if a file cannot be read or written
     */
    public static void build(Path pairsDir, Path outDir, Options o, PrintStream stdout) throws IOException {
        Files.createDirectories(outDir);
        Counts counts = new Counts();
        BufferedWriter[] outputs = new BufferedWriter[3];
        try {
            for (int i = 0; i < 3; i++) {
                outputs[i] = new BufferedWriter(new OutputStreamWriter(
                        Files.newOutputStream(outDir.resolve(SPLITS[i] + ".tsv")), StandardCharsets.UTF_8), 1 << 16);
            }
            List<String> names = new ArrayList<>();
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(pairsDir)) {
                for (Path p : ds) {
                    names.add(p.getFileName().toString());
                }
            }
            names.sort(ContextDataBuilder::compareCodePoints);
            for (String name : names) {
                if (!name.endsWith("_pairs.tsv")) {
                    continue;
                }
                int si = indexOfSplit(splitOf(name, o.validPercent, o.testPercent));
                writeChunk(name, rowsOf(pairsDir.resolve(name)), si, o, outputs[si], counts);
            }
        } finally {
            for (BufferedWriter w : outputs) {
                if (w != null) {
                    w.close();
                }
            }
        }
        printCounts(counts, o, stdout);
    }

    /**
     * Writes the context data of one split from one file that holds the rows of many chunks, such as the training data
     * of strategy 1.
     *
     * <p>The rows of a chunk are the consecutive rows with the same {@code source} column, such as
     * {@code wiki_0000010.tsv}. Each chunk is written as {@link #build(Path, Path, Options, PrintStream)} writes the file
     * {@code wiki_0000010_pairs.tsv} with the same rows, so the rows written are the same as those of {@code build}
     * for the same chunks.</p>
     *
     * <p>A row whose columns were shifted by a tab inside the bunsetsu text has no chunk name in its {@code source}
     * column. Such a row belongs to the chunk of the rows before it, so it keeps its place and its index in that chunk
     * as it has in {@code build} when the rows after it are of the same chunk. When the rows after it are of the next
     * chunk, the file does not tell which of the two chunks it came from; it is given to the chunk before it, and the
     * number of such rows is printed with the counts.</p>
     *
     * @param pairsFile the heading line and the rows of the chunks, in the order to write them
     * @param split     the split the rows are for: {@code train}, {@code valid} or {@code test}; only {@code train}
     *                  gets the rows that start or stop inside a kana tail
     * @param outFile   the file to write
     * @param o         the options
     * @param stdout    where the counts are printed
     * @throws IOException              if the file cannot be read or written
     * @throws IllegalArgumentException if {@code split} is not one of the three names, or the first row has no
     *                                  source chunk
     */
    public static void buildSplit(Path pairsFile, String split, Path outFile, Options o, PrintStream stdout)
            throws IOException {
        int si = indexOfSplit(split);
        Counts counts = new Counts();
        long boundaryRows = 0;
        try (RowReader in = new RowReader(pairsFile);
                BufferedWriter out = new BufferedWriter(new OutputStreamWriter(
                        Files.newOutputStream(outFile), StandardCharsets.UTF_8), 1 << 16)) {
            Row next = in.next();
            while (next != null) {
                String source = next.source();
                if (!isChunkName(source)) {
                    throw new IllegalArgumentException("A row of " + pairsFile + " has no source chunk: " + source);
                }
                List<Row> chunk = new ArrayList<>();
                List<Row> unnamed = new ArrayList<>();
                chunk.add(next);
                next = in.next();
                while (next != null) {
                    if (!isChunkName(next.source())) {
                        unnamed.add(next);
                    } else if (next.source().equals(source)) {
                        chunk.addAll(unnamed);
                        unnamed.clear();
                        chunk.add(next);
                    } else {
                        break;
                    }
                    next = in.next();
                }
                boundaryRows += unnamed.size();
                chunk.addAll(unnamed);
                String name = source.substring(0, source.length() - ".tsv".length()) + "_pairs.tsv";
                writeChunk(name, chunk, si, o, out, counts);
            }
        }
        stdout.print("rows with no source chunk between two chunks, given to the chunk before them: " + boundaryRows
                + "\n");
        printCounts(counts, o, stdout);
    }

    /**
     * Compares by code point, as Python compares str.
     *
     * @param a the first string
     * @param b the second string
     * @return a negative number, 0 or a positive number as {@code a} is before, equal to or after {@code b}
     */
    static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) {
                return Integer.compare(x, y);
            }
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    /**
     * Computes the CRC-32 of a string.
     *
     * @param s the string, taken as UTF-8
     * @return the CRC-32 value
     */
    public static long crc32(String s) {
        CRC32 c = new CRC32();
        c.update(s.getBytes(StandardCharsets.UTF_8));
        return c.getValue();
    }

    /**
     * {@code cut_of}: the bunsetsu [start, end) to convert.
     *
     * @param chunkName the chunk name; it seeds the random choice
     * @param index the index of the row in the chunk
     * @param readings the number of bunsetsu in the reading
     * @param kanjis the number of bunsetsu in the kanji text
     * @return {@code {start, end}}; the whole sentence {@code {0, kanjis}} if the two numbers differ
     */
    static int[] cutOf(String chunkName, int index, int readings, int kanjis) {
        if (readings != kanjis) {
            return new int[] {0, kanjis};
        }
        PyRandom rng = new PyRandom(crc32("cut:" + chunkName + ":" + index));
        int start = (int) rng.randrange(kanjis);
        int end = (int) rng.randint(start + 1, kanjis);
        return new int[] {start, end};
    }

    /**
     * Returns the index of a split in {@link #SPLITS}.
     *
     * @param split {@code train}, {@code valid} or {@code test}
     * @return 0, 1 or 2
     * @throws IllegalArgumentException if {@code split} is not one of the three names
     */
    private static int indexOfSplit(String split) {
        for (int i = 0; i < SPLITS.length; i++) {
            if (SPLITS[i].equals(split)) {
                return i;
            }
        }
        throw new IllegalArgumentException("Not a split: " + split);
    }

    /**
     * Returns whether a {@code source} column is the name of a chunk, such as {@code wiki_0000010.tsv}.
     *
     * @param source the {@code source} column of a row
     * @return {@code true} if it is the name of a chunk
     */
    static boolean isChunkName(String source) {
        return source.endsWith(".tsv");
    }

    /**
     * Returns true if the code points [from, to) are a non-empty run of hiragana or the long-vowel mark.
     *
     * @param text the code points
     * @param from the first index, included
     * @param to the last index, excluded
     * @return {@code true} if the run is not empty and made only of hiragana or {@code ー}
     */
    static boolean isHiragana(int[] text, int from, int to) {
        if (from >= to) {
            return false;
        }
        for (int i = from; i < to; i++) {
            int c = text[i];
            if (!((c >= 0x3041 && c <= 0x3096) || c == 0x30fc)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Python's {@code str.isspace()} for one char (all of them are in the BMP).
     *
     * @param c the char
     * @return {@code true} if Python takes it as a space
     */
    static boolean isPySpace(char c) {
        return (c >= 0x09 && c <= 0x0d) || (c >= 0x1c && c <= 0x20) || c == 0x85 || c == 0xa0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200a) || c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f
                || c == 0x3000;
    }

    /**
     * Concatenates the parts [from, to) with no separator.
     *
     * @param parts the parts
     * @param from the first index, included
     * @param to the last index, excluded
     * @return the joined string; empty if {@code from >= to}
     */
    private static String join(List<String> parts, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /**
     * Concatenates the parts [from, to) with {@code |} between them.
     *
     * @param parts the parts
     * @param from the first index, included
     * @param to the last index, excluded
     * @return the joined string
     */
    private static String joinBar(List<String> parts, int from, int to) {
        return String.join("|", parts.subList(from, to));
    }

    /**
     * The number of kana tail code points shared by the reading and the kanji text (see partial_end_of).
     *
     * @param reading the code points of the reading
     * @param kanji the code points of the kanji text
     * @return the length of the common end that is hiragana; 0 if there is none
     */
    private static int kanaTail(int[] reading, int[] kanji) {
        int common = 0;
        int limit = Math.min(reading.length, kanji.length);
        while (common < limit && reading[reading.length - 1 - common] == kanji[kanji.length - 1 - common]) {
            common++;
        }
        int from = reading.length - common;
        while (from < reading.length && !isHiragana(reading, from, reading.length)) {
            from++;
        }
        return reading.length - from;
    }

    /**
     * Decides, from the chunk name and the row index, whether the text before the cursor is left empty.
     *
     * @param chunkName the chunk name
     * @param index the index of the row in the chunk
     * @param emptyPercent the percentage of rows to leave empty, 0 to 100
     * @return {@code true} if the text before the cursor of this row is left empty
     */
    static boolean keepsContextEmpty(String chunkName, int index, int emptyPercent) {
        return crc32(chunkName + ":" + index) % 100 < emptyPercent;
    }

    /**
     * {@code s[-n:]} for n &gt; 0, counted in code points.
     *
     * @param s the string
     * @param n the number of code points to keep, greater than 0
     * @return the last {@code n} code points, or all of {@code s} if it is shorter
     */
    static String lastCodePoints(String s, long n) {
        int count = s.codePointCount(0, s.length());
        if (n >= count) {
            return s;
        }
        return s.substring(s.offsetByCodePoints(0, count - (int) n));
    }

    /**
     * {@code partial_end_of}: (reading, kanji) cut inside the kana tail, or null.
     *
     * @param reading the reading of one bunsetsu
     * @param kanji the kanji text of the bunsetsu
     * @param chunkName the chunk name; it seeds the random choice
     * @param index the index of the row in the chunk
     * @return the reading and kanji text each cut by the same random number of kana from the end; null if the
     *     bunsetsu has no kana tail to cut
     */
    static String[] partialEndOf(String reading, String kanji, String chunkName, int index) {
        int[] r = reading.codePoints().toArray();
        int[] k = kanji.codePoints().toArray();
        int longest = Math.min(kanaTail(r, k), Math.min(r.length - 1, k.length - 1));
        if (longest < 1) {
            return null;
        }
        PyRandom rng = new PyRandom(crc32("partial:" + chunkName + ":" + index));
        int c = (int) rng.randint(1, longest);
        return new String[] {str(r, 0, r.length - c), str(k, 0, k.length - c)};
    }

    /**
     * {@code partial_start_of}: (reading before, kanji before, the tail now to convert), or null.
     *
     * @param reading the reading of one bunsetsu
     * @param kanji the kanji text of the bunsetsu
     * @param chunkName the chunk name; it seeds the random choice
     * @param index the index of the row in the chunk
     * @return the three strings; null if the bunsetsu has no kana tail to cut
     */
    static String[] partialStartOf(String reading, String kanji, String chunkName, int index) {
        int[] r = reading.codePoints().toArray();
        int[] k = kanji.codePoints().toArray();
        int longest = Math.min(kanaTail(r, k), Math.min(r.length - 1, k.length - 1));
        if (longest < 1) {
            return null;
        }
        PyRandom rng = new PyRandom(crc32("partialstart:" + chunkName + ":" + index));
        int c = (int) rng.randint(1, longest);
        return new String[] {str(r, 0, r.length - c), str(k, 0, k.length - c), str(r, r.length - c, r.length)};
    }

    /**
     * Prints the counts of the rows written.
     *
     * @param counts the counts
     * @param o      the options
     * @param stdout where the counts are printed
     */
    private static void printCounts(Counts counts, Options o, PrintStream stdout) {
        long total = counts.rows[0] + counts.rows[1] + counts.rows[2];
        for (int i = 0; i < 3; i++) {
            stdout.print(SPLITS[i] + ": " + counts.chunks[i] + " chunks, " + counts.rows[i] + " rows\n");
        }
        stdout.print("rows marked skip (text before the cursor only): " + counts.skippedRows + "\n");
        if (o.contextChars > 0) {
            stdout.print("rows with a non-empty text before the cursor: " + counts.withContext + " of " + total + "\n");
            stdout.print("rows that start inside the sentence: " + counts.cutInSentence + " of " + total + "\n");
            stdout.print("rows that stop inside the kana tail of the last bunsetsu: " + counts.partialRows + "\n");
            stdout.print("rows that start inside the kana tail of the bunsetsu before: " + counts.partialStartRows
                    + "\n");
        }
        stdout.flush();
    }

    /**
     * {@code str.split(sep)} for a non-empty literal separator.
     *
     * @param s the string
     * @param sep the separator
     * @return the parts; one empty string for an empty {@code s}; empty parts are kept
     */
    static List<String> pySplit(String s, char sep) {
        List<String> out = new ArrayList<>();
        int from = 0;
        while (true) {
            int i = s.indexOf(sep, from);
            if (i < 0) {
                out.add(s.substring(from));
                return out;
            }
            out.add(s.substring(from, i));
            from = i + 1;
        }
    }

    /**
     * Python's {@code str.strip()}.
     *
     * @param s the string
     * @return the string without the spaces at both ends
     */
    static String pyStrip(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && isPySpace(s.charAt(a))) {
            a++;
        }
        while (b > a && isPySpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }

    /**
     * Reads the lines of a file as Python's text mode does: strict UTF-8, and \r\n, \r and \n end a line.
     *
     * @param path the file
     * @return the lines without their ends; the whole file is held in memory
     * @throws IOException if the file cannot be read or is not valid UTF-8
     */
    static List<String> readLines(Path path) throws IOException {
        List<String> lines = new ArrayList<>();
        try (LineReader in = new LineReader(path)) {
            for (String line = in.next(); line != null; line = in.next()) {
                lines.add(line);
            }
        }
        return lines;
    }

    /**
     * {@code rows_of}: the rows of a pairs file (reading with '|', kanji with '|', page, source, skip) in the order
     * of the file; the heading line and the lines with no reading or no kanji text are left out.
     *
     * @param path the file
     * @return the rows
     * @throws IOException if the file cannot be read or is not valid UTF-8
     */
    public static List<Row> rowsOf(Path path) throws IOException {
        List<Row> rows = new ArrayList<>();
        try (RowReader in = new RowReader(path)) {
            for (Row row = in.next(); row != null; row = in.next()) {
                rows.add(row);
            }
        }
        return rows;
    }

    /**
     * Decides the split of a chunk from the CRC-32 of its name.
     *
     * @param chunkName    the chunk file name
     * @param validPercent the percentage of chunks for the valid split
     * @param testPercent  the percentage of chunks for the test split
     * @return {@code valid}, {@code test} or {@code train}
     */
    public static String splitOf(String chunkName, int validPercent, int testPercent) {
        long bucket = crc32(chunkName) % 100;
        if (bucket < validPercent) {
            return "valid";
        }
        if (bucket < (long) validPercent + testPercent) {
            return "test";
        }
        return "train";
    }

    /**
     * Builds a string from the code points [from, to).
     *
     * @param cps the code points
     * @param from the first index, included
     * @param to the last index, excluded
     * @return the string
     */
    private static String str(int[] cps, int from, int to) {
        return new String(cps, from, to - from);
    }

    /**
     * Converts the katakana of a text (ァ to ヶ) to hiragana and leaves other characters as they are.
     *
     * @param text the text
     * @return the converted text
     */
    public static String toHiragana(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(c >= 'ァ' && c <= 'ヶ' ? (char) (c - 0x60) : c);
        }
        return sb.toString();
    }

    /**
     * Writes the rows of the context data of one chunk.
     *
     * @param name   the chunk name, such as {@code wiki_0000010_pairs.tsv}; it seeds the choices made for each row
     * @param rows   the rows of the chunk, in order
     * @param si     the index of the split in {@link #SPLITS}
     * @param o      the options
     * @param out    where the rows are written
     * @param counts the counts to add to
     * @throws IOException if a row cannot be written
     */
    private static void writeChunk(String name, List<Row> rows, int si, Options o, BufferedWriter out, Counts counts)
            throws IOException {
        counts.chunks[si]++;
        long cc = o.contextChars;
        String before = "";
        String pageBefore = null;
        boolean pageIsDocument = o.pageIsDocument.stream().anyMatch(name::startsWith);
        int index = -1;
        for (Row row : rows) {
            index++;
            String reading = row.reading();
            String kanji = row.kanji();
            String page = row.page();
            if (o.hiraganaSource) {
                reading = toHiragana(reading);
            }
            if (row.skip()) {
                counts.skippedRows++;
                if (cc > 0) {
                    if (!page.equals(pageBefore) && pageIsDocument) {
                        before = "";
                    }
                    pageBefore = page;
                    before = lastCodePoints(before + kanji.replace("|", ""), 4 * cc);
                }
                continue;
            }
            if (cc <= 0) {
                out.write(reading.replace("|", "") + "\t" + kanji + "\n");
                counts.rows[si]++;
                continue;
            }
            if (!page.equals(pageBefore) && pageIsDocument) {
                before = "";
            }
            pageBefore = page;
            List<String> readings = pySplit(reading, '|');
            List<String> kanjis = pySplit(kanji, '|');
            int[] cut = cutOf(name, index, readings.size(), kanjis.size());
            int start = cut[0];
            int end = cut[1];
            boolean sameCount = readings.size() == kanjis.size();
            String context = keepsContextEmpty(name, index, o.emptyPercent) ? ""
                    : lastCodePoints(before + join(kanjis, 0, start), cc);
            String source = sameCount
                    ? context + SEP_CHAR + join(readings, start, end)
                    : context + SEP_CHAR + reading.replace("|", "");
            String target = joinBar(kanjis, start, end);
            counts.withContext += context.isEmpty() ? 0 : 1;
            counts.cutInSentence += start > 0 ? 1 : 0;
            String[] startTwin = null;
            if (si == 0 && o.partialStartPercent > 0 && sameCount && start > 0
                    && crc32("twinstart:" + name + ":" + index) % 100 < o.partialStartPercent) {
                String[] c = partialStartOf(readings.get(start - 1), kanjis.get(start - 1), name, index);
                if (c != null) {
                    String twinContext = keepsContextEmpty(name, index, o.emptyPercent) ? ""
                            : lastCodePoints(before + join(kanjis, 0, start - 1) + c[1], cc);
                    List<String> ans = new ArrayList<>();
                    ans.add(c[2]);
                    ans.addAll(kanjis.subList(start, end));
                    startTwin = new String[] {
                        twinContext + SEP_CHAR + c[2] + join(readings, start, end),
                        String.join("|", ans)};
                }
            }
            before = lastCodePoints(before + kanji.replace("|", ""), 4 * cc);
            out.write(source + "\t" + target + "\n");
            counts.rows[si]++;
            if (startTwin != null) {
                out.write(startTwin[0] + "\t" + startTwin[1] + "\n");
                counts.rows[si]++;
                counts.partialStartRows++;
            }
            if (si == 0 && o.partialEndPercent > 0 && sameCount
                    && crc32("twin:" + name + ":" + index) % 100 < o.partialEndPercent) {
                String[] partial = partialEndOf(readings.get(end - 1), kanjis.get(end - 1), name, index);
                if (partial != null) {
                    String readingText = join(readings, start, end - 1) + partial[0];
                    List<String> ans = new ArrayList<>(kanjis.subList(start, end - 1));
                    ans.add(partial[1]);
                    out.write(context + SEP_CHAR + readingText + "\t" + String.join("|", ans) + "\n");
                    counts.rows[si]++;
                    counts.partialRows++;
                }
            }
        }
    }

    /** The options of the Python program, with the same defaults. */
    public static final class Options {
        /** The percentage of chunks assigned to the valid split. */
        public int validPercent = 1;
        /** The percentage of chunks assigned to the test split. */
        public int testPercent = 1;
        /** The maximum number of characters of text before the cursor; 0 writes plain reading/kanji rows. */
        public int contextChars = 0;
        /** The percentage of rows whose text before the cursor is deliberately left empty. */
        public int emptyPercent = 20;
        /** The percentage of rows that also get a twin row stopping inside the kana tail of the last bunsetsu. */
        public int partialEndPercent = 0;
        /** The percentage of rows that also get a twin row starting inside the kana tail of the bunsetsu before. */
        public int partialStartPercent = 0;
        /** The chunk-name prefixes whose pages are separate documents (the text before the cursor resets per page). */
        public List<String> pageIsDocument = new ArrayList<>(List.of("fw_"));
        /** If true, the katakana of the reading are converted to hiragana. */
        public boolean hiraganaSource = false;
    }

    /**
     * One row of a pairs file.
     *
     * @param reading the reading, with {@code |} between the bunsetsu
     * @param kanji   the kanji text, with {@code |} between the bunsetsu
     * @param page    column 3, the page number in the chunk
     * @param source  column 4, the chunk the row was made from, such as {@code wiki_0000010.tsv}; empty if absent
     * @param skip    true if column 5 is {@code skip}: the row is used only as the text before the cursor
     */
    public record Row(String reading, String kanji, String page, String source, boolean skip) { }

    /**
     * Reads the lines of a file one at a time, as Python's text mode does: strict UTF-8, and \r\n, \r and \n end a
     * line. The last line is returned only if it is not empty. A file of any size can be read.
     */
    static final class LineReader implements Closeable {
        /** The decoder of the file; it rejects malformed UTF-8. */
        private final Reader reader;
        /** The chars read from the file and not yet used; 65,536 chars. Chosen by hand; no measurement is recorded. */
        private final char[] buffer = new char[1 << 16];
        /** The number of valid chars in {@code buffer}. */
        private int length;
        /** The index in {@code buffer} of the next char. */
        private int position;
        /** The line being built. */
        private final StringBuilder cur = new StringBuilder();

        /**
         * Opens a file.
         *
         * @param path the file
         * @throws IOException if the file cannot be opened
         */
        LineReader(Path path) throws IOException {
            this.reader = new InputStreamReader(Files.newInputStream(path), StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
        }

        @Override
        public void close() throws IOException {
            reader.close();
        }

        /**
         * Returns the next line, without its end.
         *
         * @return the line, or null at the end of the file
         * @throws IOException if the file cannot be read or is not valid UTF-8
         */
        String next() throws IOException {
            cur.setLength(0);
            while (true) {
                int c = read();
                if (c < 0) {
                    return cur.length() > 0 ? cur.toString() : null;
                }
                if (c == '\r') {
                    if (peek() == '\n') {
                        read();
                    }
                    return cur.toString();
                }
                if (c == '\n') {
                    return cur.toString();
                }
                cur.append((char) c);
            }
        }

        /**
         * Returns the next char without taking it, or -1 at the end of the file.
         *
         * @return the char, or -1
         * @throws IOException if the file cannot be read
         */
        private int peek() throws IOException {
            int c = read();
            if (c >= 0) {
                position--;
            }
            return c;
        }

        /**
         * Returns the next char, or -1 at the end of the file.
         *
         * @return the char, or -1
         * @throws IOException if the file cannot be read or is not valid UTF-8
         */
        private int read() throws IOException {
            if (position == length) {
                length = reader.read(buffer);
                position = 0;
                if (length <= 0) {
                    length = 0;
                    return -1;
                }
            }
            return buffer[position++];
        }
    }

    /**
     * Reads the rows of a file one at a time, as {@link #rowsOf(Path)} reads them: the heading line and the lines that
     * have no reading or no kanji text are passed over.
     */
    static final class RowReader implements Closeable {
        /** The lines of the file. */
        private final LineReader lines;

        /**
         * Opens a file.
         *
         * @param path the file
         * @throws IOException if the file cannot be opened
         */
        RowReader(Path path) throws IOException {
            this.lines = new LineReader(path);
        }

        @Override
        public void close() throws IOException {
            lines.close();
        }

        /**
         * Returns the next row.
         *
         * @return the row, or null at the end of the file
         * @throws IOException if the file cannot be read or is not valid UTF-8
         */
        Row next() throws IOException {
            for (String line = lines.next(); line != null; line = lines.next()) {
                List<String> columns = pySplit(line, '\t');
                if (columns.size() < 2 || columns.get(0).equals("hiragana")) {
                    continue;
                }
                String reading = pyStrip(columns.get(0));
                String kanji = pyStrip(columns.get(1));
                if (reading.isEmpty() || kanji.isEmpty()) {
                    continue;
                }
                return new Row(reading, kanji, columns.size() > 2 ? columns.get(2) : "",
                        columns.size() > 3 ? columns.get(3) : "", columns.size() > 4 && columns.get(4).equals("skip"));
            }
            return null;
        }
    }

    /** The counts of the rows written, printed at the end of a build. */
    private static final class Counts {
        /** The number of chunks of each split. */
        final int[] chunks = new int[3];
        /** The number of rows written for each split. */
        final long[] rows = new long[3];
        /** The number of rows with a non-empty text before the cursor. */
        long withContext;
        /** The number of rows that start inside the sentence. */
        long cutInSentence;
        /** The number of twin rows that stop inside the kana tail. */
        long partialRows;
        /** The number of twin rows that start inside the kana tail of the bunsetsu before. */
        long partialStartRows;
        /** The number of rows marked skip. */
        long skippedRows;
    }
}
