package com.github.oogasawa.slmime.dataprocessing.corpus;

import javax.xml.stream.*;
import java.io.*;
import java.util.*;

/**
 * Prints the readings that JMdict gives to kanji headwords, as hard word-level facts to check a reading against. It is
 * a command-line tool used by hand; no other class uses it, and it keeps no state.
 *
 * <p>Usage: {@code java -Djdk.xml.entityExpansionLimit=0 -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.JmdictLook JMdict_e 並立 受精 ...}
 */
public class JmdictLook {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public JmdictLook() {
    }
    /**
     * Prints one line {@code headword => readings} for every headword given, the readings of all the entries that
     * have the headword joined by the middle dot, or {@code (not found)}.
     *
     * @param args {@code args[0]} is the uncompressed JMdict XML file; every following argument is a headword
     * @throws Exception if {@code args} is empty or the file cannot be read or parsed
     */
    public static void main(String[] args) throws Exception {
        Set<String> want = new HashSet<>();
        for (int i = 1; i < args.length; i++) want.add(args[i]);

        Map<String, LinkedHashSet<String>> map = new HashMap<>();   // keb -> readings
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
                    for (String k : kebs)
                        if (want.contains(k))
                            map.computeIfAbsent(k, x -> new LinkedHashSet<>()).addAll(rebs);
                cur = null;
            }
        }
        for (int i = 1; i < args.length; i++) {
            LinkedHashSet<String> s = map.get(args[i]);
            System.out.println(args[i] + " => " + (s == null ? "(not found)" : String.join("・", s)));
        }
    }
}
