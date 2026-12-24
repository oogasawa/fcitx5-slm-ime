package com.github.oogasawa.slmime.dataprocessing.corpus;

import javax.xml.stream.*;
import java.io.*;
import java.util.*;
import java.util.logging.Logger;
import java.util.regex.*;

/**
 * Builds a dictionary from the title of a Japanese Wikipedia article to its reading, from a Wikipedia XML dump. It is
 * a command-line tool; its output is the file that {@link DictLook} looks up and that {@link ReadingCheck} reads.
 *
 * <p>The input is the dump, as a .bz2 file given as the argument or, with no argument, as decompressed XML on the
 * standard input. The output, on the standard output, has a line {@code title TAB readings TAB defaultsort} for
 * every article whose title contains a kanji and whose lead gives a reading or a sort key. Only articles of the main
 * namespace (ns 0) are read, and redirects are not. The reading is the first run of kana in a parenthesis of the lead,
 * such as {@code '''受精'''（じゅせい）とは}, which gives {@code じゅせい}; several readings are joined by commas.
 * {@code DEFAULTSORT} is kept as a coarse cross-check: it is the sound without the voicing marks, so it is lossy.
 *
 * <p>This is a first-cut extractor; the patterns are meant to be refined after looking at the output against the
 * pairs that are made.
 *
 * <p>Usage, with the .bz2 file ({@code corpus-VERSION-shaded.jar} carries commons-compress):
 * {@code java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.WikiTermDict jawiki-latest-pages-articles.xml.bz2 > term_reading_dict.tsv}
 * or with a decompressed stream:
 * {@code cat jawiki.xml | java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.WikiTermDict > term_reading_dict.tsv}
 */
public class WikiTermDict {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public WikiTermDict() {
    }

    /** Logger of this class; it receives the counts at the end of a run. */
    private static final Logger LOG = Logger.getLogger(WikiTermDict.class.getName());

    /** Matches a character of the CJK unified ideographs (the common block and extension A), that is, a kanji. */
    private static final Pattern HAS_KANJI =
        Pattern.compile("[\\u4E00-\\u9FFF\\u3400-\\u4DBF]");

    /**
     * Matches the first parenthesis whose content starts with a kana run. Group 1 is the leading run of hiragana,
     * katakana, long mark, middle dot, space and comma.
     */
    private static final Pattern LEAD_READING =
        Pattern.compile("（[\\s　]*([\\u3041-\\u3096\\u30A1-\\u30FA\\u30FC・、 　]+)");

    /** Matches a line that starts a section; the lead of an article ends there. */
    private static final Pattern SECTION_HEADING = Pattern.compile("(?m)^=+[^=\\n]+=+[ \\t]*$");

    /** Matches the {@code DEFAULTSORT} magic word (also in its Japanese names); group 1 is its value. */
    private static final Pattern DEFAULTSORT =
        Pattern.compile("\\{\\{\\s*(?:DEFAULTSORT|デフォルトソート|drsort)\\s*[:：]\\s*([^}|]+)");

    /** Matches a clean hiragana reading candidate: hiragana, including the small kana, and the long mark. */
    private static final Pattern HIRAGANA_ONLY =
        Pattern.compile("^[\\u3041-\\u3096\\u30FC]+$");

    /**
     * Writes the line of an article to the output when it has a reading or a sort key.
     *
     * @param title the title of the article
     * @param text  the wikitext of the article
     * @param out   receives {@code title TAB readings TAB defaultsort}, the readings joined by commas, with an empty
     *              column for what is missing
     * @return {@code true} if a line was written; {@code false} for a redirect (the text starts with
     *         {@code #REDIRECT}, {@code #redirect}, {@code #転送} or {@code #リダイレクト}) and for an article that has
     *         neither a reading nor a sort key
     */
    static boolean emit(String title, String text, PrintStream out) {
        String t = text.stripLeading();
        if (t.startsWith("#REDIRECT") || t.startsWith("#redirect")
                || t.startsWith("#転送") || t.startsWith("#リダイレクト")) return false;

        // reading(s) from the first kana parenthesis in the lead
        List<String> rs = new ArrayList<>();
        Matcher m = LEAD_READING.matcher(lead(text));
        if (m.find()) {
            for (String part : m.group(1).split("[、 　]")) {
                String p = kataToHira(part.replace("・", "").trim());
                if (!p.isEmpty() && HIRAGANA_ONLY.matcher(p).matches()) rs.add(p);
            }
        }
        String readings = String.join(",", rs);

        // defaultsort (coarse, seion) for cross-check
        String ds = "";
        Matcher d = DEFAULTSORT.matcher(text);
        if (d.find()) ds = kataToHira(d.group(1).trim());

        if (readings.isEmpty() && ds.isEmpty()) return false;
        out.print(title); out.print('\t');
        out.print(readings); out.print('\t');
        out.println(ds);
        return true;
    }

    /**
     * Turns katakana into hiragana, because readings are sometimes written in katakana.
     *
     * @param s the text
     * @return the text with the katakana from {@code ァ} to {@code ヶ} replaced by their hiragana; other characters
     *         are kept
     */
    private static String kataToHira(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'ァ' && c <= 'ヶ') c -= 0x60;
            b.append(c);
        }
        return b.toString();
    }

    /**
     * Returns the lead of an article: the text before its first section heading.
     *
     * @param text the wikitext of the article
     * @return the text before the first heading, or all of it when there is no heading
     */
    private static String lead(String text) {
        Matcher h = SECTION_HEADING.matcher(text);
        return h.find() ? text.substring(0, h.start()) : text;
    }

    /**
     * Reads the dump and writes the dictionary to the standard output; the class comment says what the lines are. The
     * numbers of pages and of lines are logged at the end.
     *
     * @param args {@code args[0]}, if there is one, is the .bz2 dump; without it the standard input is read as
     *             decompressed XML
     * @throws Exception if the dump cannot be read or is not well-formed XML
     */
    public static void main(String[] args) throws Exception {
        // Input: a .bz2 dump file (arg 0) decompressed in-process, or stdin.
        InputStream raw;
        if (args.length > 0) {
            raw = new org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(
                new BufferedInputStream(new FileInputStream(args[0]), 1 << 20), true);
        } else {
            raw = System.in;
        }

        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        XMLStreamReader r = f.createXMLStreamReader(
            new BufferedInputStream(raw, 1 << 20), "UTF-8");
        PrintStream out = new PrintStream(
            new BufferedOutputStream(System.out, 1 << 20), false, "UTF-8");

        String title = null, ns = null, text = null, cur = null;
        long pages = 0, emitted = 0;

        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                String n = r.getLocalName();
                if (n.equals("page")) { title = null; ns = null; text = null; }
                cur = (n.equals("title") || n.equals("ns") || n.equals("text")) ? n : null;
            } else if (ev == XMLStreamConstants.CHARACTERS && cur != null) {
                String v = r.getText();
                if (cur.equals("title")) title = v;
                else if (cur.equals("ns")) ns = v.trim();
                else if (cur.equals("text")) text = v;   // coalescing => full text
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                if (r.getLocalName().equals("page")) {
                    pages++;
                    if ("0".equals(ns) && title != null && text != null
                            && HAS_KANJI.matcher(title).find()) {
                        if (emit(title, text, out)) emitted++;
                    }
                }
                cur = null;
            }
        }
        out.flush();
        LOG.info("pages=" + pages + " emitted=" + emitted);
    }
}
