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
 * the source stays within {@code maxLen} characters. The hints come from the dictionary only; no hint like an earlier
 * choice of a user (written {@code reading~word}) is ever made.</p>
 *
 * <p>All lengths and cuts are counted in code points, as Python counts characters. An object is not changed after it
 * is made, so any thread may use it.</p>
 */
public final class HintRows {

    private static final Logger logger = Logger.getLogger(HintRows.class.getName());

    /** The mark between the parts of a source. */
    public static final char SEP = '\u001f';

    private static final char DICTIONARY_MARK = '=';
    private static final int BATCH_ROWS = 4096;

    private final Map<String, List<String>> words;
    private final int[] lengths;
    private final int most;
    private final int maxLen;
    private final int dropPercent;
    private final boolean answerAware;
    private final int wrongPercent;

    /**
     * Makes the converter of the rows.
     *
     * @param words          the words of the dictionary by reading, from {@link #loadHardWords(Path, int)}
     * @param shortest       the shortest reading of a hint, in kana
     * @param most           the most hints from the dictionary in a row
     * @param maxLen         the longest source, in characters
     * @param dropPercent    the share of the training rows, in percent, left without hints
     */
    public HintRows(Map<String, List<String>> words, int shortest, int most, int maxLen, int dropPercent) {
        this(words, shortest, most, maxLen, dropPercent, false, 0);
    }

    private HintRows(Map<String, List<String>> words, int shortest, int most, int maxLen, int dropPercent,
                     boolean answerAware, int wrongPercent) {
        this.words = words;
        if (most < 1) {
            throw new IllegalArgumentException("most must be at least 1, not " + most);
        }
        this.most = most;
        this.maxLen = maxLen;
        this.dropPercent = dropPercent;
        this.answerAware = answerAware;
        this.wrongPercent = wrongPercent;
        Set<Integer> distinct = new HashSet<>();
        for (String reading : words.keySet()) {
            int n = reading.codePointCount(0, reading.length());
            if (n >= shortest) {
                distinct.add(n);
            }
        }
        this.lengths = distinct.stream().sorted((a, b) -> b - a).mapToInt(Integer::intValue).toArray();
    }

    /**
     * Adds to the hints one wrong hint, for the share {@code wrongPercent} of the rows: a word of the dictionary whose
     * reading is a stretch of the typed reading, as the engine would offer it, and which the answer does not have. A
     * chosen row without such a word stays as it is. The row, the word and its place are chosen by the checksum of the
     * source, the same ones every time. The row keeps at most {@code most} hints: the last right one makes room.
     */
    private void addWrongHint(List<Hint> found, int[] reading, String answer, long key) {
        if (key % 100 >= wrongPercent) {
            return;
        }
        List<Hint> wrong = wrongCandidates(reading, answer);
        if (wrong.isEmpty()) {
            return;
        }
        long pick = key / 100;
        if (found.size() >= most) {
            found.remove(found.size() - 1);
        }
        found.add((int) (pick / wrong.size() % (found.size() + 1)), wrong.get((int) (pick % wrong.size())));
    }

    /**
     * Makes the converter of the rows of strategy 1 for version 4. Its training rows get the words of the dictionary
     * whose reading is in the typed reading <em>and</em> that the answer has (the answer without the {@code |} marks),
     * so that the model learns to believe the hints it is given, as a user's dictionary is small and its words are
     * meant. Of the rows that have a hint, the share {@code wrongPercent} is chosen to get one wrong hint: a word of
     * the dictionary whose reading is in the typed reading and which the answer does not have. Only the chosen rows
     * that have such a word get one, so the share of the rows with a wrong hint is smaller. The rows of the test data
     * ({@link #convertLine}) know no answer, and get the hints of the engine.
     *
     * @param words        the words of the dictionary by reading, from {@link #loadHardWords(Path, int)}
     * @param shortest     the shortest reading of a hint, in kana
     * @param most         the most hints in a row, wrong one included
     * @param maxLen       the longest source, in characters
     * @param wrongPercent the share of the hinted training rows, in percent, chosen to get a wrong hint
     * @return the converter
     */
    public static HintRows answerAware(Map<String, List<String>> words, int shortest, int most, int maxLen,
                                       int wrongPercent) {
        return new HintRows(words, shortest, most, maxLen, 0, true, wrongPercent);
    }

    private Batch convertBatch(List<String> lines, long firstRow, boolean training) {
        StringBuilder sb = new StringBuilder();
        long hinted = 0;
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
            }
        }
        return new Batch(sb.toString(), lines.size(), hinted);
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
                }
            }
        } finally {
            system.terminate();
        }
        logger.log(Level.INFO, "{0}: {1} rows, {2} with hints", new Object[] {out, rows, hinted});
        return new Counts(rows, hinted);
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
        return withHints(line.substring(0, tab), null) + "\t" + line.substring(tab + 1) + "\n";
    }

    /**
     * Converts a row of the training data or the validation data: dictionary hints, and no hints for the share
     * {@code dropPercent} of the rows. With {@link #answerAware}, the hints are those the answer has, and some are
     * wrong.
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
        return withHints(source, answerAware ? target.replace("|", "") : null) + "\t" + target + "\n";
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

    private static long crc32(String s) {
        CRC32 crc = new CRC32();
        crc.update(s.getBytes(StandardCharsets.UTF_8));
        return crc.getValue();
    }

    private List<Hint> hints(int[] reading, String answer) {
        List<Hint> found = new ArrayList<>();
        for (int n : lengths) {
            for (int i = 0; i + n <= reading.length; i++) {
                String key = sub(reading, i, i + n);
                List<String> candidates = words.get(key);
                if (candidates == null) {
                    continue;
                }
                for (String word : candidates) {
                    if ((answer == null || answer.contains(word))
                            && found.stream().noneMatch(h -> h.word().equals(word))) {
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

    private static int len(String s) {
        return s.codePointCount(0, s.length());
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

    private static String sub(int[] cps, int from, int to) {
        return new String(cps, from, to - from);
    }

    private static int tab(String line) {
        int tab = line.indexOf('\t');
        if (tab < 0) {
            throw new IllegalArgumentException("no tab in the row");
        }
        return tab;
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

    /** The source with its dictionary hints; with the answer, only those it has, and for some rows a wrong one. */
    private String withHints(String source, String answer) {
        int sep = source.lastIndexOf(SEP);
        String context = sep < 0 ? "" : source.substring(0, sep);
        String reading = sep < 0 ? source : source.substring(sep + 1);
        List<Hint> found = new ArrayList<>();
        found.addAll(hints(reading.codePoints().toArray(), answer));
        if (answer != null && !found.isEmpty()) {
            addWrongHint(found, reading.codePoints().toArray(), answer, crc32(source));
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

    /**
     * The hints of every word of the dictionary whose reading is a stretch of the typed reading and which the answer
     * does not have, each word once, the longest readings first.
     */
    private List<Hint> wrongCandidates(int[] reading, String answer) {
        Map<String, Hint> wrong = new LinkedHashMap<>();
        for (int n : lengths) {
            for (int i = 0; i + n <= reading.length; i++) {
                String key = sub(reading, i, i + n);
                for (String word : words.getOrDefault(key, List.of())) {
                    if (!answer.contains(word)) {
                        wrong.putIfAbsent(word, new Hint(key, word, DICTIONARY_MARK));
                    }
                }
            }
        }
        return new ArrayList<>(wrong.values());
    }

    /**
     * The numbers of the rows that {@link #convertFile} wrote.
     *
     * @param rows       the rows written
     * @param hintedRows the rows whose source has hints
     */
    public record Counts(long rows, long hintedRows) {
    }

    private record Batch(String text, long rows, long hinted) {
    }

    private record Hint(String reading, String word, char mark) {
    }
}
