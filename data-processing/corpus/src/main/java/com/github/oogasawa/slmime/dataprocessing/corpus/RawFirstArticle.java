package com.github.oogasawa.slmime.dataprocessing.corpus;

import javax.xml.stream.*;
import java.io.*;

/**
 * Prints the raw title and the first characters of the wikitext of the first article (namespace 0) of a bz2 Wikipedia
 * dump, to look at what the dump holds before {@link WikiTextExtractor} strips it. It is a command-line tool used by
 * hand; no other class uses it, and it keeps no state. Redirects are not skipped.
 *
 * <p>Usage: {@code java -cp corpus-VERSION-shaded.jar -Djdk.xml...=0 com.github.oogasawa.slmime.dataprocessing.corpus.RawFirstArticle dump.bz2 500}
 */
public class RawFirstArticle {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public RawFirstArticle() {
    }
    /**
     * Writes the title, the namespace and the first characters of the text of the first article to the standard output
     * as three lines of pseudo-XML, and returns; nothing is written when the dump has no article.
     *
     * @param a {@code a[0]} is the .bz2 dump; the optional {@code a[1]} is the number of characters of the text to
     *          print, 500 when it is missing (a shorter text is printed whole)
     * @throws Exception if {@code a} is empty, {@code a[1]} is not a number, or the dump cannot be read or parsed
     */
    public static void main(String[] a) throws Exception {
        int max = a.length > 1 ? Integer.parseInt(a[1]) : 500;
        InputStream raw = new org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(
            new BufferedInputStream(new FileInputStream(a[0])), true);
        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        XMLStreamReader r = f.createXMLStreamReader(new BufferedInputStream(raw), "UTF-8");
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
                if (r.getLocalName().equals("page") && "0".equals(ns) && title != null && text != null) {
                    String t = text.length() > max ? text.substring(0, max) : text;
                    System.out.println("<title>" + title + "</title>");
                    System.out.println("<ns>0</ns>");
                    System.out.println("<text>" + t + "</text>");
                    return;
                }
                cur = null;
            }
        }
    }
}
