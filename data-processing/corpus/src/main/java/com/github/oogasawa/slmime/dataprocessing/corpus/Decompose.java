package com.github.oogasawa.slmime.dataprocessing.corpus;

import javax.xml.stream.*;
import java.io.*;
import java.util.*;
import java.util.logging.Logger;

/**
 * Prototype of a greedy longest-match decomposer of compound words over the kanji headwords of JMdict. It is a
 * command-line tool used by hand; no other class uses it, and it keeps no state.
 *
 * <p>The grammar is {@code compound := <JMdict keb> compound | epsilon}, applied greedily: at each position the longest
 * JMdict headword that is a prefix of the rest is emitted with its first reading, and the position moves past it. A
 * character that starts no headword is emitted alone with {@code ?}. For example, a compound of two headwords is
 * printed as {@code word1|word2|} with their readings.
 *
 * <p>Usage: {@code java -Djdk.xml.entityExpansionLimit=0 -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.Decompose JMdict_e 多細胞動物 受精 ...}
 */
public class Decompose {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public Decompose() {
    }

    /** Logger of this class; it receives the counts at the end of a run. */
    private static final Logger LOG = Logger.getLogger(Decompose.class.getName());

    /**
     * Reads the headwords of JMdict and prints the decomposition of each word given on the command line.
     *
     * <p>Headwords longer than 16 characters are not read; the reading of a headword is the first one of the first
     * entry that has the headword. The program holds the whole table in memory.
     *
     * @param args {@code args[0]} is the uncompressed JMdict XML file; every following argument is a word to
     *             decompose
     * @throws Exception if {@code args} is empty or the file cannot be read or parsed
     */
    public static void main(String[] args) throws Exception {
        Map<String, List<String>> dict = new HashMap<>();     // keb -> readings
        int maxLen = 1, CAP = 16;

        XMLInputFactory f = XMLInputFactory.newInstance();
        f.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        f.setProperty(XMLInputFactory.SUPPORT_DTD, Boolean.TRUE);
        XMLStreamReader r = f.createXMLStreamReader(
            new BufferedInputStream(new FileInputStream(args[0])), "UTF-8");
        List<String> kebs = new ArrayList<>(), rebs = new ArrayList<>();
        String cur = null;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                cur = r.getLocalName();
                if (cur.equals("entry")) { kebs.clear(); rebs.clear(); }
            } else if (ev == XMLStreamConstants.CHARACTERS && cur != null) {
                String v = r.getText();
                if (cur.equals("keb")) kebs.add(v);
                else if (cur.equals("reb")) rebs.add(v);
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                if (r.getLocalName().equals("entry"))
                    for (String k : kebs) {
                        if (k.length() > CAP) continue;
                        dict.computeIfAbsent(k, x -> new ArrayList<>(rebs));
                        if (k.length() > maxLen) maxLen = k.length();
                    }
                cur = null;
            }
        }
        LOG.info("dict entries=" + dict.size() + " maxKebLen=" + maxLen);

        for (int i = 1; i < args.length; i++) {
            String s = args[i];
            StringBuilder pieces = new StringBuilder(), reading = new StringBuilder();
            int pos = 0; boolean complete = true;
            while (pos < s.length()) {
                int hit = -1;
                for (int len = Math.min(maxLen, s.length() - pos); len >= 1; len--) {
                    String sub = s.substring(pos, pos + len);
                    if (dict.containsKey(sub)) { hit = len;
                        pieces.append(sub).append('|');
                        reading.append(dict.get(sub).get(0)).append('|');
                        pos += len; break;
                    }
                }
                if (hit < 0) { pieces.append(s.charAt(pos)).append("?|");
                    reading.append("?|"); pos++; complete = false; }
            }
            System.out.println(s + "  =>  " + pieces + "   reading: " + reading
                + (complete ? "" : "  (has an element that is not in the dictionary)"));
        }
    }
}
