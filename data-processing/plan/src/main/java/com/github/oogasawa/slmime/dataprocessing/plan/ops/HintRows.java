package com.github.oogasawa.slmime.dataprocessing.plan.ops;

import com.scivicslab.pojoactor.core.ActorSystem;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.CRC32;

/**
 * Puts the words of a dictionary in front of the source of the rows of the context data, as hints that the model can
 * copy. It is the Java form of {@code prep/add_hints.py} (without its {@code --fields} option, which no run of
 * strategy 2 uses), and gives the same bytes for the same rows, the same tables and the same limits.
 *
 * <p>A row is {@code source TAB target}. The source of a row with hints is
 * {@code reading=word reading=word ... SEP text-before-the-cursor SEP reading}, and a row without hints keeps the form
 * {@code text-before-the-cursor SEP reading}; {@code SEP} is U+001F. The words are those whose reading is a stretch
 * of the typed reading at least {@code shortest} kana long and that are at least {@code fewestChars} characters long,
 * the longest readings first, at most {@code most} of them. The text before the cursor is cut from the left so that
 * the source stays within {@code maxLen} characters. For the share {@code historyPercent} of the training rows (chosen
 * by the CRC-32 of the source) one or two hints like the earlier choices of a user are added, written
 * {@code reading~word}, half of them right and half wrong.</p>
 *
 * <p>All lengths and cuts are counted in code points, as Python counts characters. An object is not changed after it
 * is made, so any thread may use it.</p>
 */
public final class HintRows {

    private static final Logger logger = Logger.getLogger(HintRows.class.getName());

    /** The mark between the parts of a source. */
    public static final char SEP = '\u001f';

    private static final char DICTIONARY_MARK = '=';
    private static final char HISTORY_MARK = '~';
    private static final int HISTORY_LONGEST = 16;
    private static final int SPELLING_LONGEST = 6;
    /** About the depth at which the recursive matcher of {@code add_hints.py} fails with a RecursionError. */
    private static final int MOST_TOKENS = 980;
    private static final String MARKS = "、。「」『』（）()・，．,.!?！？";
    private static final int BATCH_ROWS = 4096;

    /**
     * A word of the table of the user's choices.
     *
     * @param word  the word
     * @param entry the entry of the dictionary that the word is a spelling of
     */
    public record HistoryWord(String word, String entry) {
    }

    /**
     * The numbers of the rows that {@link #convertFile} wrote.
     *
     * @param rows        the rows written
     * @param hintedRows  the rows whose source has hints
     * @param historyRows the rows whose hints include one like a choice of the user ({@code ~})
     */
    public record Counts(long rows, long hintedRows, long historyRows) {
    }

    private record Hint(String reading, String word, char mark) {
    }

    private record Spelling(String reading, String entry) {
    }

    private final Map<String, List<String>> words;
    private final int[] lengths;
    private final int most;
    private final int maxLen;
    private final int dropPercent;
    private final Map<String, List<HistoryWord>> history;
    private final Map<String, List<Spelling>> spellings = new LinkedHashMap<>();
    private final int historyPercent;

    /**
     * Makes the converter of the rows.
     *
     * @param words          the words of the dictionary by reading, from {@link #loadHardWords(Path, int)}
     * @param shortest       the shortest reading of a hint, in kana
     * @param most           the most hints from the dictionary in a row
     * @param maxLen         the longest source, in characters
     * @param dropPercent    the share of the training rows, in percent, left without hints
     * @param history        the common words by reading, from {@link #loadHistoryTable(Path)}; empty for no hints
     *                       like the user's choices
     * @param historyPercent the share of the training rows, in percent, that get such hints
     */
    public HintRows(Map<String, List<String>> words, int shortest, int most, int maxLen, int dropPercent,
                    Map<String, List<HistoryWord>> history, int historyPercent) {
        this.words = words;
        this.most = most;
        this.maxLen = maxLen;
        this.dropPercent = dropPercent;
        this.history = history;
        this.historyPercent = historyPercent;
        Set<Integer> distinct = new HashSet<>();
        for (String reading : words.keySet()) {
            int n = reading.codePointCount(0, reading.length());
            if (n >= shortest) {
                distinct.add(n);
            }
        }
        this.lengths = distinct.stream().sorted((a, b) -> b - a).mapToInt(Integer::intValue).toArray();
        for (Map.Entry<String, List<HistoryWord>> e : history.entrySet()) {
            for (HistoryWord w : e.getValue()) {
                spellings.computeIfAbsent(w.word(), k -> new ArrayList<>()).add(new Spelling(e.getKey(), w.entry()));
            }
        }
    }

    /**
     * Reads the table of hard words: lines of {@code reading TAB word ...}.
     *
     * @param path        the table
     * @param fewestChars the fewest characters of a word that is kept
     * @return the kept words by reading, in the order of the file
     * @throws IOException              if the table cannot be read
     * @throws IllegalArgumentException if a line has no word
     */
    public static Map<String, List<String>> loadHardWords(Path path, int fewestChars) throws IOException {
        Map<String, List<String>> words = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            long n = 0;
            while ((line = reader.readLine()) != null) {
                n++;
                String[] c = line.split("\t", 3);
                if (c.length < 2) {
                    throw new IllegalArgumentException(path + ":" + n + ": no word on the line");
                }
                if (c[1].codePointCount(0, c[1].length()) >= fewestChars) {
                    words.computeIfAbsent(c[0], k -> new ArrayList<>()).add(c[1]);
                }
            }
        }
        return words;
    }

    /**
     * Reads the table of common words: lines of {@code reading TAB word TAB entry}; lines with fewer columns are
     * skipped.
     *
     * @param path the table
     * @return the words and entries by reading, in the order of the file
     * @throws IOException if the table cannot be read
     */
    public static Map<String, List<HistoryWord>> loadHistoryTable(Path path) throws IOException {
        Map<String, List<HistoryWord>> table = new LinkedHashMap<>();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] c = line.split("\t", -1);
                if (c.length >= 3) {
                    table.computeIfAbsent(c[0], k -> new ArrayList<>()).add(new HistoryWord(c[1], c[2]));
                }
            }
        }
        return table;
    }

    /**
     * Converts a row of the test data: dictionary hints only, and no row is left without them by chance.
     *
     * @param line a row {@code source TAB target}, without the line end
     * @return the row with hints, with a line end
     * @throws IllegalArgumentException if the row has no tab
     */
    public String convertLine(String line) {
        int tab = tab(line);
        return withHints(line.substring(0, tab), "") + "\t" + line.substring(tab + 1) + "\n";
    }

    /**
     * Converts a row of the training data or the validation data: dictionary hints, hints like the user's choices
     * for some rows, and no hints for the share {@code dropPercent} of the rows.
     *
     * @param line a row {@code source TAB target}, without the line end
     * @return the row with hints, with a line end
     * @throws IllegalArgumentException if the row has no tab
     */
    public String convertTrainingLine(String line) {
        int tab = tab(line);
        String source = line.substring(0, tab);
        String target = line.substring(tab + 1);
        if (crc32(source) % 100 < dropPercent) {
            return source + "\t" + target + "\n";
        }
        return withHints(source, target) + "\t" + target + "\n";
    }

    /**
     * Converts a file of rows, line by line, so that a file of any size can be converted, and writes the rows in the
     * order of the input.
     *
     * @param in       the context data
     * @param out      the file to write
     * @param training true for training or validation data ({@link #convertTrainingLine}), false for test data
     *                 ({@link #convertLine})
     * @param workers  the number of threads of the managed thread pool of a POJO-actor {@code ActorSystem}, which
     *                 converts the rows
     * @return the numbers of rows
     * @throws IOException if a file cannot be read or written, or a row has no tab
     */
    public Counts convertFile(Path in, Path out, boolean training, int workers) throws IOException {
        ActorSystem system = new ActorSystem("hint-rows", workers);
        ExecutorService pool = system.getManagedThreadPool();
        ArrayDeque<Future<Batch>> pending = new ArrayDeque<>();
        long rows = 0;
        long hinted = 0;
        long historical = 0;
        try (BufferedReader reader = Files.newBufferedReader(in, StandardCharsets.UTF_8);
             BufferedWriter writer = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            long firstRow = 1;
            boolean more = true;
            while (more) {
                List<String> lines = new ArrayList<>(BATCH_ROWS);
                String line;
                while (lines.size() < BATCH_ROWS && (line = reader.readLine()) != null) {
                    lines.add(line);
                }
                more = lines.size() == BATCH_ROWS;
                long first = firstRow;
                firstRow += lines.size();
                if (!lines.isEmpty()) {
                    pending.add(pool.submit(() -> convertBatch(lines, first, training)));
                }
                while (pending.size() >= workers * 4 || (!more && !pending.isEmpty())) {
                    Batch b = take(pending.poll());
                    writer.write(b.text);
                    rows += b.rows;
                    hinted += b.hinted;
                    historical += b.history;
                }
            }
        } finally {
            system.terminate();
        }
        logger.log(Level.INFO, "{0}: {1} rows, {2} with hints, {3} with hints like choices",
                new Object[] {out, rows, hinted, historical});
        return new Counts(rows, hinted, historical);
    }

    private record Batch(String text, long rows, long hinted, long history) {
    }

    private static Batch take(Future<Batch> f) throws IOException {
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while converting rows", e);
        } catch (ExecutionException e) {
            throw new IOException("A row could not be converted: " + e.getCause().getMessage(), e.getCause());
        }
    }

    private Batch convertBatch(List<String> lines, long firstRow, boolean training) {
        StringBuilder sb = new StringBuilder();
        long hinted = 0;
        long history = 0;
        long row = firstRow;
        for (String line : lines) {
            String converted;
            try {
                converted = training ? convertTrainingLine(line) : convertLine(line);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Row " + row + ": " + e.getMessage(), e);
            }
            row++;
            sb.append(converted);
            int tab = converted.indexOf('\t');
            String source = converted.substring(0, tab);
            if (count(source, SEP) == 2) {
                hinted++;
                String head = source.substring(0, source.indexOf(SEP));
                if (head.indexOf(HISTORY_MARK) >= 0) {
                    history++;
                }
            }
        }
        return new Batch(sb.toString(), lines.size(), hinted, history);
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    private static int tab(String line) {
        int tab = line.indexOf('\t');
        if (tab < 0) {
            throw new IllegalArgumentException("no tab in the row");
        }
        return tab;
    }

    private static long crc32(String s) {
        CRC32 crc = new CRC32();
        crc.update(s.getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }

    private static String sub(int[] cps, int from, int to) {
        return new String(cps, from, to - from);
    }

    private static int len(String s) {
        return s.codePointCount(0, s.length());
    }

    /** The source with its hints; with the text of the row, the hints like the user's choices too, for some rows. */
    private String withHints(String source, String text) {
        int sep = source.lastIndexOf(SEP);
        String context = sep < 0 ? "" : source.substring(0, sep);
        String reading = sep < 0 ? source : source.substring(sep + 1);
        List<Hint> found = new ArrayList<>();
        for (Hint h : hints(reading.codePoints().toArray())) {
            found.add(h);
        }
        if (!text.isEmpty() && !history.isEmpty()) {
            long key = crc32(source);
            if (key % 100 < historyPercent) {
                found.addAll(historyHints(reading, text, new PythonRandom(key), found));
            }
        }
        if (found.isEmpty()) {
            return source;
        }
        StringBuilder head = new StringBuilder();
        for (int i = 0; i < found.size(); i++) {
            Hint h = found.get(i);
            if (i > 0) {
                head.append(' ');
            }
            head.append(h.reading()).append(h.mark()).append(h.word());
        }
        head.append(SEP);
        int room = maxLen - len(head.toString()) - 1 - len(reading);
        if (room < 0) {
            return source;
        }
        int[] c = context.codePoints().toArray();
        int start = Math.max(0, c.length - room);
        return head + sub(c, start, c.length) + SEP + reading;
    }

    private List<Hint> hints(int[] reading) {
        List<Hint> found = new ArrayList<>();
        for (int n : lengths) {
            for (int i = 0; i + n <= reading.length; i++) {
                String key = sub(reading, i, i + n);
                List<String> candidates = words.get(key);
                if (candidates == null) {
                    continue;
                }
                for (String word : candidates) {
                    if (found.stream().noneMatch(h -> h.word().equals(word))) {
                        found.add(new Hint(key, word, DICTIONARY_MARK));
                        if (found.size() == most) {
                            return found;
                        }
                    }
                }
            }
        }
        return found;
    }

    private static boolean isKanji(int cp) {
        return (cp >= 0x3400 && cp <= 0x9fff) || (cp >= 0xf900 && cp <= 0xfaff) || cp == 0x3005 || cp == 0x3006
                || cp == 0x30f6;
    }

    private static boolean hasKanji(String s) {
        return s.codePoints().anyMatch(HintRows::isKanji);
    }

    private static boolean isKana(int cp) {
        return (cp >= 0x3041 && cp <= 0x3096) || (cp >= 0x30a1 && cp <= 0x30fa) || cp == 0x30fc;
    }

    /** Whether Python's {@code str.isspace} holds, which is what {@code \s} of a Python pattern means. */
    private static boolean isSpace(int cp) {
        return (cp >= 0x09 && cp <= 0x0d) || (cp >= 0x1c && cp <= 0x20) || cp == 0x85 || cp == 0xa0 || cp == 0x1680
                || (cp >= 0x2000 && cp <= 0x200a) || cp == 0x2028 || cp == 0x2029 || cp == 0x202f || cp == 0x205f
                || cp == 0x3000;
    }

    private static boolean isMark(int cp) {
        return isSpace(cp) || MARKS.indexOf(cp) >= 0;
    }

    /** A character that a run of the alignment is made of: neither a kana nor a mark. */
    private static boolean isRunChar(int cp) {
        return !isKana(cp) && !isMark(cp);
    }

    /** The reading of each bunsetsu, or null where the reading cannot be cut (see {@code align} of add_hints.py). */
    private static String[] align(String readingText, String[] texts) {
        int[] reading = readingText.codePoints().toArray();
        List<Integer> tokens = new ArrayList<>(); // a kana or a mark, or -1 for a run
        int[] ends = new int[texts.length];
        int previousEnd = 0;
        for (int k = 0; k < texts.length; k++) {
            int[] cps = texts[k].codePoints().toArray();
            int i = 0;
            while (i < cps.length) {
                int cp = cps[i];
                if (isKana(cp)) {
                    tokens.add(cp >= 0x30a1 && cp <= 0x30f6 ? cp - 0x60 : cp);
                    i++;
                } else if (isRunChar(cp)) {
                    while (i < cps.length && isRunChar(cps[i])) {
                        i++;
                    }
                    tokens.add(-1);
                } else {
                    if (cp != '\n') {
                        tokens.add(cp);
                    }
                    i++;
                }
            }
            if (tokens.size() == previousEnd) {
                return null;
            }
            ends[k] = tokens.size();
            previousEnd = ends[k];
        }
        int[] t = tokens.stream().mapToInt(Integer::intValue).toArray();
        if (t.length > MOST_TOKENS) {
            return null;
        }
        Set<Long> failed = new HashSet<>();
        int[] at = new int[t.length + 1];
        if (!match(t, reading, 0, 0, failed, at)) {
            return null;
        }
        at[t.length] = reading.length;
        String[] out = new String[texts.length];
        int start = 0;
        for (int i = 0; i < texts.length; i++) {
            out[i] = sub(reading, at[start], at[ends[i]]);
            start = ends[i];
        }
        return out;
    }

    private static boolean match(int[] tokens, int[] reading, int t, int r, Set<Long> failed, int[] at) {
        if (t == tokens.length) {
            return r == reading.length;
        }
        long key = ((long) t << 32) | r;
        if (failed.contains(key)) {
            return false;
        }
        at[t] = r;
        if (tokens[t] == -1) {
            for (int k = r + 1; k <= reading.length; k++) {
                if (match(tokens, reading, t + 1, k, failed, at)) {
                    return true;
                }
            }
        } else if (r < reading.length && reading[r] == tokens[t] && match(tokens, reading, t + 1, r + 1, failed, at)) {
            return true;
        }
        failed.add(key);
        return false;
    }

    /** Whether align cut the reading right between two bunsetsu (see {@code _sure_border} of add_hints.py). */
    private static boolean sureBorder(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) {
            return true;
        }
        int l = left.codePointBefore(left.length());
        int r = right.codePointAt(0);
        return !(isRunChar(l) && isRunChar(r));
    }

    private String wrongSpelling(String[] texts, String[] readings, PythonRandom rng) {
        String textString = String.join("", texts);
        String reading = String.join("", readings);
        int[] text = textString.codePoints().toArray();
        List<String> choices = new ArrayList<>();
        for (int i = 0; i < text.length; i++) {
            for (int n = 2; n <= Math.min(SPELLING_LONGEST, text.length - i); n++) {
                String here = sub(text, i, i + n);
                if (!hasKanji(here) || (i > 0 && isKanji(text[i - 1])) || (i + n < text.length && isKanji(text[i + n]))) {
                    continue;
                }
                List<Spelling> candidates = spellings.get(here);
                if (candidates == null) {
                    continue;
                }
                for (Spelling s : candidates) {
                    if (reading.contains(s.reading())) {
                        for (HistoryWord w : history.getOrDefault(s.reading(), List.of())) {
                            if (!w.entry().equals(s.entry())) {
                                choices.add(sub(text, 0, i) + w.word() + sub(text, i + n, text.length));
                            }
                        }
                    }
                }
            }
        }
        int start = 0;
        for (String t : texts) {
            int end = t.length();
            while (end > 0 && (t.charAt(end - 1) == '、' || t.charAt(end - 1) == '。')) {
                end--;
            }
            String bare = t.substring(0, end);
            if (!bare.isEmpty() && !hasKanji(bare)) {
                int bareLen = len(bare);
                for (HistoryWord w : history.getOrDefault(bare, List.of())) {
                    choices.add(sub(text, 0, start) + w.word() + sub(text, start + bareLen, text.length));
                }
            }
            start += len(t);
        }
        choices.removeIf(c -> c.equals(textString));
        return choices.isEmpty() ? null : rng.choice(choices);
    }

    private List<Hint> historyHints(String reading, String target, PythonRandom rng, List<Hint> taken) {
        String[] texts = target.split("\\|", -1);
        String[] readings = align(reading, texts);
        if (readings == null || texts.length < 2) {
            return List.of();
        }
        List<Integer> pairs = new ArrayList<>();
        for (int i = 0; i < texts.length - 1; i++) {
            String both = texts[i] + texts[i + 1];
            if (hasKanji(both) && len(readings[i] + readings[i + 1]) <= HISTORY_LONGEST
                    && both.indexOf(DICTIONARY_MARK) < 0 && both.indexOf(HISTORY_MARK) < 0 && both.indexOf(' ') < 0
                    && both.indexOf(SEP) < 0
                    && (i == 0 || sureBorder(texts[i - 1], texts[i]))
                    && (i + 2 == texts.length || sureBorder(texts[i + 1], texts[i + 2]))) {
                pairs.add(i);
            }
        }
        rng.shuffle(pairs);
        List<Hint> found = new ArrayList<>();
        int times = rng.randInt(1, 2);
        for (int round = 0; round < times; round++) {
            boolean right = rng.random() < 0.3;
            for (int i : pairs) {
                String word = right ? texts[i] + texts[i + 1]
                        : wrongSpelling(Arrays.copyOfRange(texts, i, i + 2), Arrays.copyOfRange(readings, i, i + 2), rng);
                if (word != null && noneHas(taken, word) && noneHas(found, word)) {
                    found.add(new Hint(readings[i] + readings[i + 1], word, HISTORY_MARK));
                    pairs.remove(Integer.valueOf(i));
                    break;
                }
            }
        }
        return found;
    }

    private static boolean noneHas(List<Hint> hints, String word) {
        return hints.stream().noneMatch(h -> h.word().equals(word));
    }
}
