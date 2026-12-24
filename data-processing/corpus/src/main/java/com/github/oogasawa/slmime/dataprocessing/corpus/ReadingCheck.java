package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;

/**
 * Stage 3: checks the readings an LLM gave to each bunsetsu against two dictionaries, without changing them.
 *
 * <p>Input rows are {@code hiragana TAB kanji TAB page TAB source}, where the hiragana and the kanji are both cut
 * into bunsetsu by {@code '|'} and the n-th bunsetsu of one side answers the n-th of the other.
 *
 * <p>For each kanji bunsetsu the longest head that is a dictionary headword is looked up (an optional kana prefix
 * of up to two characters and a kana tail such as a particle or okurigana are set aside). The readings the
 * dictionaries give for that head, plus the prefix and tail, are the expected readings. If the LLM's reading is one
 * of them the bunsetsu agrees; otherwise it is listed as a mismatch with every expected reading. Nothing is
 * replaced.
 *
 * <p>This is a command-line tool used by hand; no other class uses it. The first dictionary is the file that
 * {@link WikiTermDict} writes, the second is {@code JMdict_e}. The dictionary is a static map filled once by
 * {@code main}, so the class is not safe for several runs in one JVM or for concurrent use.
 *
 * <p>Example: the pair {@code とうきょうに|いく} / {@code 東京に|行く} agrees if the dictionaries give
 * {@code とうきょう} for {@code 東京}; if the LLM had written {@code ひがしきょうに}, the row is listed as a
 * mismatch with the expected reading {@code とうきょうに}.
 *
 * <p>Usage:
 * <pre>
 * java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.ReadingCheck \
 *     check term_reading_dict.tsv JMdict_e out_dir pairs1.tsv pairs2.tsv ...
 * </pre>
 * It writes {@code out_dir/mismatches.tsv} and prints the counts; each file {@code out_dir/annotated/NAME} carries
 * a fifth column {@code kanji=expected1/expected2} for every mismatching bunsetsu (the first four columns are
 * unchanged).
 */
public class ReadingCheck {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public ReadingCheck() {
    }

    /** Logger of this class; it receives the usage message and the dictionary sizes. */
    private static final Logger LOG = Logger.getLogger(ReadingCheck.class.getName());

    /**
     * Maps a headword to its readings in hiragana, merged from the two dictionaries.
     *
     * <p>The initial capacity {@code 1 << 21} (about two million) is Chosen by hand; no measurement is recorded.
     */
    static final Map<String, Set<String>> DICT = new HashMap<>(1 << 21);

    /**
     * Particles and endings that may follow a headword; a tail made only of these is accepted. Longer ones come
     * first.
     */
    static final String[] PARTICLES = {"から", "まで", "より", "など", "だけ", "しか", "ばかり", "さえ", "こそ", "でも", "では", "には", "とは", "への", "での",
            "との", "として", "という", "による", "により", "について", "にて", "です", "ます", "である", "であり", "でした", "でしょう", "だった", "ない",
            "が", "を", "に", "の", "は", "で", "と", "も", "へ", "や", "か", "ね", "よ", "な", "だ", "し", "て"};

    /**
     * Adds one reading of a headword to {@link #DICT} if it is plausible.
     *
     * @param head the headword, usually with kanji
     * @param reading the reading; katakana is turned into hiragana and punctuation is dropped before the check
     */
    static void add(String head, String reading) {
        String r = norm(reading);
        if (!plausible(head, r)) return;
        DICT.computeIfAbsent(head, x -> new TreeSet<>()).add(r);
    }

    /**
     * Returns the text between two markers.
     *
     * @param s the text; it must contain {@code a}
     * @param a the start marker
     * @param b the end marker
     * @return the text after the first {@code a} and before the next {@code b}, or up to the end of {@code s} if
     *     {@code b} does not follow
     */
    static String between(String s, String a, String b) {
        int i = s.indexOf(a) + a.length(), j = s.indexOf(b, i);
        return j < 0 ? s.substring(i) : s.substring(i, j);
    }

    /**
     * Returns the readings the dictionaries expect for a bunsetsu.
     *
     * <p>Needs {@link #DICT} to be loaded. A head must have at least two characters and a kanji; the tail after it
     * must be empty or particles only.
     *
     * @param k the bunsetsu in kanji, such as {@code 東京に}
     * @return the readings with prefix and tail added, such as {@code とうきょうに}; null if no head of the bunsetsu
     *     is a headword or the tail is not made of particles
     */
    static Set<String> expected(String k) {
        int n = k.length();
        for (int s = 0; s <= Math.min(2, n - 1); s++) {
            if (s > 0 && !isKana(k.substring(0, s))) break;
            String prefix = norm(k.substring(0, s));
            for (int e = n; e > s; e--) {
                String head = k.substring(s, e);
                if (!hasKanji(head) || head.length() < 2) continue;
                Set<String> rs = DICT.get(head);
                if (rs == null) continue;
                String tail = k.substring(e);
                String tailTrimmed = trimPunct(tail);
                if (!particlesOnly(tailTrimmed)) continue;      // not a plain headword + particles: leave it alone
                String t = norm(tailTrimmed);
                Set<String> exp = new TreeSet<>();
                for (String r : rs) exp.add(prefix + r + t);
                return exp;
            }
        }
        return null;
    }

    /**
     * Tells whether a text holds digits or Latin letters, whose year, date and name forms the dictionaries read in
     * their own ways.
     *
     * @param s the text
     * @return true if it holds an ASCII or full-width digit or letter
     */
    static boolean hasForeign(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= 0xFF10 && c <= 0xFF5A)) return true;
        }
        return false;
    }

    /**
     * Tells whether a text holds a kanji or the iteration mark.
     *
     * @param s the text
     * @return true if it holds a CJK ideograph (basic block or extension A) or {@code 々}
     */
    static boolean hasKanji(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x4E00 && c <= 0x9FFF) || c == '々' || (c >= 0x3400 && c <= 0x4DBF)) return true;
        }
        return false;
    }

    /**
     * Tells whether a text is made only of hiragana, katakana and the long-vowel mark.
     *
     * @param s the text
     * @return true if every character is kana or {@code ー}; also true for the empty text
     */
    static boolean isKana(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean hira = c >= 0x3041 && c <= 0x3096, kata = c >= 0x30A1 && c <= 0x30FA, mark = c == 'ー';
            if (!(hira || kata || mark)) return false;
        }
        return true;
    }

    /**
     * Loads {@code JMdict_e} into {@link #DICT}: the {@code keb} headwords and {@code reb} readings of each
     * {@code entry}, read line by line.
     *
     * <p>Only headwords with a kanji are kept; every reading of an entry is paired with every such headword.
     *
     * @param p the JMdict file, with each tag at the start of its own line
     * @throws IOException if the file cannot be read
     */
    static void loadJmdict(Path p) throws IOException {
        List<String> kebs = new ArrayList<>(), rebs = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            String l;
            while ((l = br.readLine()) != null) {
                if (l.startsWith("<entry>")) { kebs.clear(); rebs.clear(); }
                else if (l.startsWith("<keb>")) kebs.add(between(l, "<keb>", "</keb>"));
                else if (l.startsWith("<reb>")) rebs.add(between(l, "<reb>", "</reb>"));
                else if (l.startsWith("</entry>")) {
                    for (String k : kebs) if (hasKanji(k)) for (String r : rebs) add(k, r);
                }
            }
        }
    }

    /**
     * Loads {@code term_reading_dict.tsv} into {@link #DICT}: headword, a tab, readings separated by commas, a tab
     * and the default sort key.
     *
     * <p>Lines with fewer than two columns or a headword without kanji are skipped.
     *
     * @param p the term dictionary file written by {@link WikiTermDict}
     * @throws IOException if the file cannot be read
     */
    static void loadWiki(Path p) throws IOException {
        try (BufferedReader br = Files.newBufferedReader(p)) {
            String l;
            while ((l = br.readLine()) != null) {
                String[] c = l.split("\t", -1);
                if (c.length < 2 || !hasKanji(c[0])) continue;
                for (String r : c[1].split("[,、]")) add(c[0], r.strip());
            }
        }
    }

    /**
     * Runs the check and writes the mismatch list and the annotated files.
     *
     * <p>Creates {@code out_dir/annotated}, writes {@code out_dir/mismatches.tsv} and the annotated copies, and
     * prints the counts to stdout. If the arguments are too few or the first is not {@code check}, it logs the
     * usage and ends the JVM with status 2. A row with fewer than four columns, or whose hiragana and kanji have
     * different numbers of bunsetsu, is copied with an empty fifth column; the latter is counted as skipped.
     *
     * @param a {@code a[0]} is {@code check}; {@code a[1]} the term dictionary; {@code a[2]} the JMdict file;
     *     {@code a[3]} the output directory; {@code a[4]} onward the pair files, each with a header line
     * @throws Exception if a file cannot be read or written, or two input files have the same file name
     */
    public static void main(String[] a) throws Exception {
        if (a.length < 5 || !a[0].equals("check")) {
            LOG.severe("usage: check term_reading_dict.tsv JMdict_e out_dir pairs.tsv...");
            System.exit(2);
        }
        Set<Path> names = new HashSet<>();
        for (int i = 4; i < a.length; i++) {
            if (!names.add(Paths.get(a[i]).getFileName())) {
                throw new IllegalArgumentException("two input files have the name " + Paths.get(a[i]).getFileName()
                        + ", and their annotated files would overwrite each other");
            }
        }
        loadWiki(Paths.get(a[1]));
        int wiki = DICT.size();
        loadJmdict(Paths.get(a[2]));
        LOG.info("dictionary: wikipedia headwords=" + wiki + ", merged headwords=" + DICT.size());

        Path out = Paths.get(a[3]);
        Files.createDirectories(out.resolve("annotated"));
        long bunsetsu = 0, withKanji = 0, hit = 0, agree = 0, mismatch = 0, skipped = 0;
        try (PrintStream mm = new PrintStream(Files.newOutputStream(out.resolve("mismatches.tsv")), false, "UTF-8")) {
            mm.println("file\tline\tkanji\tllm_reading\texpected_readings");
            for (int i = 4; i < a.length; i++) {
                Path in = Paths.get(a[i]);
                try (BufferedReader br = Files.newBufferedReader(in);
                     PrintStream ann = new PrintStream(Files.newOutputStream(out.resolve("annotated").resolve(in.getFileName())), false, "UTF-8")) {
                    String l = br.readLine();           // header
                    if (l == null) continue;            // an empty file has no rows
                    ann.println(l + "\tdict_diff");
                    int n = 1;
                    while ((l = br.readLine()) != null) {
                        n++;
                        String[] c = l.split("\t", -1);
                        if (c.length < 4) { ann.println(l + "\t"); continue; }
                        String[] hs = c[0].split("\\|", -1), ks = c[1].split("\\|", -1);
                        StringBuilder diff = new StringBuilder();
                        if (hs.length != ks.length) { skipped++; ann.println(l + "\t"); continue; }
                        for (int j = 0; j < ks.length; j++) {
                            bunsetsu++;
                            if (!hasKanji(ks[j]) || hasForeign(ks[j])) continue;
                            withKanji++;
                            Set<String> exp = expected(ks[j]);
                            if (exp == null) continue;
                            hit++;
                            String got = norm(hs[j]);
                            if (exp.contains(got) || partOf(exp, got)) { agree++; continue; }
                            mismatch++;
                            String e = String.join("/", exp);
                            mm.println(in.getFileName() + "\t" + n + "\t" + ks[j] + "\t" + hs[j] + "\t" + e);
                            if (diff.length() > 0) diff.append(';');
                            diff.append(ks[j]).append('=').append(e);
                        }
                        ann.println(l + "\t" + diff);
                    }
                }
            }
        }
        System.out.println("bunsetsu=" + bunsetsu + " with_kanji=" + withKanji + " dictionary_hit=" + hit
                + " agree=" + agree + " mismatch=" + mismatch + " rows_skipped(count differs)=" + skipped);
    }

    /**
     * Turns katakana into hiragana and drops punctuation and spaces.
     *
     * @param s the text
     * @return the normalized text
     */
    static String norm(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x30A1 && c <= 0x30F6) c = (char) (c - 0x60);
            if ("、。,.!?！？ 　」『』「（）()・".indexOf(c) >= 0) continue;
            b.append(c);
        }
        return b.toString();
    }

    /**
     * Tells whether a text is empty or a concatenation of the particles of {@link #PARTICLES}.
     *
     * @param s the text
     * @return true if the whole text can be split into particles
     */
    static boolean particlesOnly(String s) {
        boolean[] ok = new boolean[s.length() + 1];
        ok[0] = true;
        for (int i = 0; i < s.length(); i++) {
            if (!ok[i]) continue;
            for (String p : PARTICLES) if (s.startsWith(p, i)) ok[i + p.length()] = true;
        }
        return ok[s.length()];
    }

    /**
     * Tells whether an expected reading is only the family or given name (Wikipedia gives one of them) and begins
     * or ends the LLM's reading.
     *
     * @param exp the expected readings
     * @param got the LLM's reading, normalized
     * @return true if some expected reading of at least two characters is shorter than {@code got} and is its
     *     start or end
     */
    static boolean partOf(Set<String> exp, String got) {
        for (String r : exp) if (r.length() >= 2 && r.length() < got.length() && (got.startsWith(r) || got.endsWith(r))) return true;
        return false;
    }

    /**
     * Tells whether a reading can be a reading of a headword: it must be plain kana and its length must fit the
     * headword.
     *
     * @param head the headword
     * @param reading the reading, normalized
     * @return true if the reading is non-empty kana, at least as long as the headword minus the number of
     *     {@code 々} in it, and at most four times the headword length plus two
     */
    static boolean plausible(String head, String reading) {
        if (reading.isEmpty() || !isKana(reading)) return false;
        long iteration = head.chars().filter(ch -> ch == '々').count();
        return reading.length() >= head.length() - iteration && reading.length() <= 4 * head.length() + 2;
    }

    /**
     * Removes closing punctuation and spaces from the end of a text.
     *
     * @param s the text
     * @return the text without trailing punctuation, spaces and closing brackets
     */
    static String trimPunct(String s) {
        int e = s.length();
        while (e > 0 && "、。,.!?！？ 　」』）)".indexOf(s.charAt(e - 1)) >= 0) e--;
        return s.substring(0, e);
    }
}
