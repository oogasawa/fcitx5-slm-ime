package com.github.oogasawa.slmime.dataprocessing.corpus;

import javax.xml.stream.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.logging.Logger;
import java.util.regex.*;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Extracts plain-text prose paragraphs from a Japanese Wikipedia XML dump.
 *
 * <p>Reads the .bz2 dump (arg 0), decompresses it in-process, and writes TSV to stdout: a title, a tab and a
 * paragraph, one line per non-empty prose paragraph. Only main-namespace (ns=0) non-redirect articles are emitted.
 * Wikitext markup (templates, tables, refs, file/category links, decoration) is stripped heuristically, which is
 * good enough for silver-label training text but is not a perfect MediaWiki parse. Optional arg 1 is the maximum
 * number of articles to emit (for sampling and validation).
 *
 * <p>This class is run by hand to make the {@code title TAB paragraph} file that {@link WikiToChunks} reads;
 * {@link AddWikiTitle} and other classes in this package use {@link #articles(Path)} and
 * {@link #paragraphsOf(String)} directly. The static methods keep no state, so they are safe to call from several
 * threads; one {@link Articles} reader must be used by one thread at a time.
 *
 * <p>Example: an article titled {@code 富士山} whose wikitext holds one prose paragraph yields one output line,
 * {@code 富士山}, a tab, and that paragraph with its markup removed.
 *
 * <p>Usage:
 *   java -cp corpus-VERSION-shaded.jar \
 *     -Djdk.xml.maxGeneralEntitySizeLimit=0 -Djdk.xml.totalEntitySizeLimit=0 \
 *     com.github.oogasawa.slmime.dataprocessing.corpus.WikiTextExtractor jawiki-latest-pages-articles.xml.bz2 [maxArticles] > jawiki_text.tsv
 */
public class WikiTextExtractor {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public WikiTextExtractor() {
    }

    /** Logger of this class; the tool writes its page, article and paragraph counts to it when it ends. */
    private static final Logger LOG = Logger.getLogger(WikiTextExtractor.class.getName());

    /** Matches one hiragana, katakana or kanji character; a paragraph without one is not Japanese prose. */
    private static final Pattern HAS_KANJI = Pattern.compile("[\\u3040-\\u30FF\\u4E00-\\u9FFF]");

    // Precompiled cleaners (order matters; applied in sequence).

    /** Matches an HTML comment, which may span lines. */
    private static final Pattern COMMENT   = Pattern.compile("(?s)<!--.*?-->");
    /** Matches a {@code ref} element with its content, such as a footnote. */
    private static final Pattern REF_BLOCK  = Pattern.compile("(?is)<ref[^>]*>.*?</ref>");
    /** Matches a self-closing {@code ref} element. */
    private static final Pattern REF_SELF   = Pattern.compile("(?is)<ref[^>]*/>");
    // Formulas: replaced with a sentinel so the whole paragraph can be dropped.
    /** Matches a {@code math}, {@code chem} or {@code ce} element with its content (a formula). */
    private static final Pattern MATH_BLOCK = Pattern.compile("(?is)<(math|chem|ce)[^>]*>.*?</\\1>");
    /** The sentinel character that replaces a formula; a paragraph that still holds it is dropped. */
    private static final char FORMULA_MARK = '￿';
    /** Matches a non-prose element (gallery, table, code and similar) with its content. */
    private static final Pattern TAG_BLOCK  = Pattern.compile(
        "(?is)<(gallery|table|syntaxhighlight|source|code|pre|timeline|score|mapframe|maplink|nowiki|div|span)[^>]*>.*?</\\1>");
    /** Matches any remaining HTML tag; the tag is removed and its text content is kept. */
    private static final Pattern HTML_TAG   = Pattern.compile("(?s)<[^>]+>");
    /** Matches a wikitext table that holds no braces; nested tables are removed from the inside, repeatedly. */
    private static final Pattern TABLE      = Pattern.compile("(?s)\\{\\|[^{]*?\\|\\}");
    /** Matches a template with no template inside it; nested templates are removed from the inside, repeatedly. */
    private static final Pattern TEMPLATE   = Pattern.compile("\\{\\{[^{}]*\\}\\}");
    /** Matches a file, image, media or category link, in English or Japanese. */
    private static final Pattern MEDIA_LINK = Pattern.compile(
        "(?is)\\[\\[\\s*(File|Image|Media|Category|ファイル|画像|カテゴリ|メディア)\\s*:[^\\[\\]]*(\\[\\[[^\\]]*\\]\\])?[^\\[\\]]*\\]\\]");
    /** Matches a piped wiki link; group 1 is the display text. */
    private static final Pattern LINK_PIPE  = Pattern.compile("\\[\\[[^\\]|]*\\|([^\\]|]*)\\]\\]");
    /** Matches a plain wiki link; group 1 is the target, which is also the display text. */
    private static final Pattern LINK_PLAIN = Pattern.compile("\\[\\[([^\\]|]*)\\]\\]");
    /** Matches an external link with a label; group 1 is the label. */
    private static final Pattern EXT_LINK_T = Pattern.compile("\\[https?://\\S+\\s+([^\\]]*)\\]");
    /** Matches an external link without a label. */
    private static final Pattern EXT_LINK   = Pattern.compile("\\[https?://\\S+\\]");
    /** Matches a run of blanks other than line feeds; a run is replaced by one space. */
    private static final Pattern WS         = Pattern.compile("[ \\t\\x0B\\f\\r]+");

    /**
     * Returns the articles of a .bz2 dump, in dump order, as a lazy stream.
     *
     * <p>Closing the stream closes the dump, so use it in try-with-resources. The dump is read while the stream is
     * consumed; the stream is sequential and not safe to share between threads.
     *
     * @param dump the .bz2 dump of Japanese Wikipedia pages and articles; it must exist and be readable
     * @return the main-namespace, non-redirect articles in the order of the dump
     * @throws IOException if the dump cannot be opened
     */
    public static Stream<Article> articles(Path dump) throws IOException {
        Articles articles = new Articles(dump);
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(articles, Spliterator.ORDERED), false)
            .onClose(() -> {
                try {
                    articles.close();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
    }

    /**
     * Tells whether the inside of a wiki link names a file, image, media or category page.
     *
     * @param inner the text between the brackets of a link, such as {@code File:a.png|caption}
     * @return true if the text before the first colon, compared without case and blanks, is one of the English or
     *     Japanese namespace names; false if there is no colon or the prefix is another word
     */
    private static boolean isMediaOrCat(String inner) {
        int c = inner.indexOf(':');
        if (c < 0) return false;
        String p = inner.substring(0, c).trim().toLowerCase(Locale.ROOT);
        return p.equals("file") || p.equals("image") || p.equals("media") || p.equals("category")
            || p.equals("ファイル") || p.equals("画像") || p.equals("カテゴリ") || p.equals("メディア");
    }

    /**
     * Runs the tool: writes the paragraphs of the dump in {@code args[0]} to stdout.
     *
     * <p>Each output line is the article title, a tab and one paragraph, in UTF-8. Progress counts are logged when
     * the run ends.
     *
     * @param args {@code args[0]} is the path of the .bz2 dump (required); {@code args[1]} is the maximum number of
     *     articles to write (optional; the default is all of them)
     * @throws Exception if {@code args[0]} is missing, the dump cannot be read or is not valid XML, {@code args[1]}
     *     is not a number, or writing to stdout fails
     */
    public static void main(String[] args) throws Exception {
        long maxArticles = (args.length > 1) ? Long.parseLong(args[1]) : Long.MAX_VALUE;

        PrintStream out = new PrintStream(new BufferedOutputStream(System.out, 1 << 20), false, "UTF-8");
        long pages, emitted = 0, paras = 0;
        try (Articles articles = new Articles(Path.of(args[0]))) {
            while (emitted < maxArticles && articles.hasNext()) {
                Article a = articles.next();
                String titleTab = a.title() + "\t";
                for (String p : a.paragraphs()) {
                    out.print(titleTab);
                    out.println(p);
                    paras++;
                }
                emitted++;
            }
            pages = articles.pages();
        }
        out.flush();
        // System.out swallows write errors, and so does the PrintStream over it; both keep the flag
        if (out.checkError() || System.out.checkError()) {
            throw new IOException("writing the paragraphs failed");
        }
        LOG.info("pages=" + pages + " articles=" + emitted + " paragraphs=" + paras);
    }

    /**
     * Returns the prose paragraphs of an article's wikitext with the markup stripped, in order.
     *
     * <p>A line is dropped if it is a heading or list item, held a formula, a file reference or a URL, still
     * contains markup characters, is shorter than 8 characters, or has no Japanese character.
     *
     * @param wikitext the wikitext of one article; it must not be null
     * @return the paragraphs that remain; empty if none remain
     */
    public static List<String> paragraphsOf(String wikitext) {
        String s = wikitext;
        s = COMMENT.matcher(s).replaceAll("");
        s = REF_BLOCK.matcher(s).replaceAll("");
        s = REF_SELF.matcher(s).replaceAll("");
        s = MATH_BLOCK.matcher(s).replaceAll(String.valueOf(FORMULA_MARK));  // mark formulas
        s = TAG_BLOCK.matcher(s).replaceAll("");
        // tables and templates can nest: strip innermost repeatedly
        for (int i = 0; i < 8; i++)  { String t = TABLE.matcher(s).replaceAll("");    if (t.equals(s)) break; s = t; }
        for (int i = 0; i < 12; i++) { String t = TEMPLATE.matcher(s).replaceAll(""); if (t.equals(s)) break; s = t; }
        s = stripLinks(s);                          // [[...]] incl. File/Category, nesting-safe
        s = EXT_LINK_T.matcher(s).replaceAll("$1");
        s = EXT_LINK.matcher(s).replaceAll("");
        s = HTML_TAG.matcher(s).replaceAll("");
        s = s.replace("'''''", "").replace("'''", "").replace("''", "");

        List<String> paragraphs = new ArrayList<>();
        for (String line : s.split("\n")) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            char c0 = t.charAt(0);
            // drop headings, list/table/definition markers, leftover braces/pipes
            if (c0 == '=' || c0 == '|' || c0 == '!' || c0 == '*' || c0 == '#'
                    || c0 == ':' || c0 == ';' || c0 == '{' || c0 == '}') continue;
            t = WS.matcher(t).replaceAll(" ").strip();
            // drop paragraphs that contained a formula, a stray file ref, or a URL
            if (t.indexOf(FORMULA_MARK) >= 0 || t.contains("File:") || t.contains("http")) continue;
            // safety net: drop any line still carrying markup residue
            if (t.indexOf('[') >= 0 || t.indexOf(']') >= 0 || t.indexOf('{') >= 0
                    || t.indexOf('}') >= 0 || t.indexOf('<') >= 0 || t.indexOf('>') >= 0) continue;
            // keep only lines that actually contain Japanese and are prose-length
            if (t.length() < 8) continue;
            if (!HAS_KANJI.matcher(t).find()) continue;
            paragraphs.add(t);
        }
        return paragraphs;
    }

    /**
     * Removes the double-bracket wiki links of a text with correct nesting.
     *
     * <p>File, image and category links are dropped whole (caption and all); ordinary links become their display
     * text, the part after the last vertical bar.
     *
     * @param s the wikitext; it must not be null
     * @return the text without the links
     */
    private static String stripLinks(String s) {
        StringBuilder b = new StringBuilder(s.length());
        int i = 0, n = s.length();
        while (i < n) {
            if (i + 1 < n && s.charAt(i) == '[' && s.charAt(i + 1) == '[') {
                int depth = 1, j = i + 2, innerStart = j;
                while (j < n && depth > 0) {
                    if (j + 1 < n && s.charAt(j) == '[' && s.charAt(j + 1) == '[') { depth++; j += 2; }
                    else if (j + 1 < n && s.charAt(j) == ']' && s.charAt(j + 1) == ']') { depth--; j += 2; }
                    else j++;
                }
                String inner = s.substring(innerStart, Math.max(innerStart, j - 2));
                if (!isMediaOrCat(inner)) {
                    String disp = stripLinks(inner);          // resolve nested links in caption/text
                    int p = disp.lastIndexOf('|');
                    b.append(p >= 0 ? disp.substring(p + 1) : disp);
                }
                i = j;
            } else {
                b.append(s.charAt(i));
                i++;
            }
        }
        return b.toString();
    }

    /**
     * A main-namespace, non-redirect article of the dump: its title and its wikitext.
     *
     * @param title the article title
     * @param wikitext the raw wikitext of the article
     */
    public record Article(String title, String wikitext) {

        /**
         * Returns the prose paragraphs of the article, in order, as {@code main} writes them after the title.
         *
         * @return the paragraphs; see {@link WikiTextExtractor#paragraphsOf(String)}
         */
        public List<String> paragraphs() {
            return paragraphsOf(wikitext);
        }
    }

    /**
     * Reads the articles of a .bz2 dump one at a time. {@link #pages()} is the number of pages read so far, articles
     * or not.
     */
    public static final class Articles implements Iterator<Article>, Closeable {

        /** The decompressed stream of the dump; closed with the reader. */
        private final InputStream in;
        /** The XML reader on the dump. */
        private final XMLStreamReader r;
        /** The article read ahead by {@code hasNext}, or null if none is waiting. */
        private Article next;
        /** The number of pages read so far, articles or not. */
        private long pages;

        /**
         * Opens a dump.
         *
         * @param dump the .bz2 dump
         * @throws IOException if the dump cannot be opened
         */
        public Articles(Path dump) throws IOException {
            in = new org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(
                new BufferedInputStream(Files.newInputStream(dump), 1 << 20), true);
            XMLInputFactory f = XMLInputFactory.newInstance();
            f.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
            // The whole dump is far larger than the JDK's default entity size limits; 0 means no limit.
            f.setProperty("jdk.xml.maxGeneralEntitySizeLimit", "0");
            f.setProperty("jdk.xml.totalEntitySizeLimit", "0");
            try {
                r = f.createXMLStreamReader(new BufferedInputStream(in, 1 << 20), "UTF-8");
            } catch (XMLStreamException e) {
                in.close();
                throw new IOException(e);
            }
        }

        /**
         * Tells whether another article follows, reading ahead to find out.
         *
         * @return true if another article is available
         * @throws UncheckedIOException if the dump is not valid XML
         */
        @Override
        public boolean hasNext() {
            if (next == null) {
                try {
                    next = read();
                } catch (XMLStreamException e) {
                    throw new UncheckedIOException(new IOException(e));
                }
            }
            return next != null;
        }

        /**
         * Returns the next article.
         *
         * @return the article
         * @throws NoSuchElementException if there is no article left
         * @throws UncheckedIOException if the dump is not valid XML
         */
        @Override
        public Article next() {
            if (!hasNext()) throw new NoSuchElementException();
            Article a = next;
            next = null;
            return a;
        }

        /**
         * Returns the number of pages read so far, articles or not.
         *
         * @return the count of pages
         */
        public long pages() {
            return pages;
        }

        /**
         * Reads pages until an article is found.
         *
         * @return the next article, or null at the end of the dump
         * @throws XMLStreamException if the dump is not valid XML
         */
        private Article read() throws XMLStreamException {
            String title = null, ns = null, text = null, cur = null;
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
                    else if (cur.equals("text")) text = v;
                } else if (ev == XMLStreamConstants.END_ELEMENT) {
                    if (r.getLocalName().equals("page")) {
                        pages++;
                        if ("0".equals(ns) && title != null && text != null) {
                            String lead = text.stripLeading();
                            if (!lead.startsWith("#REDIRECT") && !lead.startsWith("#redirect")
                                    && !lead.startsWith("#転送") && !lead.startsWith("#リダイレクト")) {
                                return new Article(title, text);
                            }
                        }
                    }
                    cur = null;
                }
            }
            return null;
        }

        @Override
        public void close() throws IOException {
            try {
                r.close();
            } catch (XMLStreamException e) {
                throw new IOException(e);
            } finally {
                in.close();
            }
        }
    }
}
