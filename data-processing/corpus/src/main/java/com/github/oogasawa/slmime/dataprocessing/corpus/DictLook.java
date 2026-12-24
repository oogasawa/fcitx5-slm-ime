package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Looks up headwords in a {@code term_reading_dict.tsv}, the file {@link WikiTermDict} writes, without {@code grep}. It
 * is a command-line tool used by hand; no other class uses it, and it keeps no state.
 *
 * <p>Usage: {@code java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.DictLook dict.tsv 受精 多細胞動物 ...}
 */
public class DictLook {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public DictLook() {
    }
    /**
     * Prints one line {@code word => dictionary line} for every word given, or {@code (not found)}, and then the number
     * of entries of the dictionary.
     *
     * <p>The headword of a line is the text before its first tab; when a headword is on several lines, the first line
     * is kept, and a line that starts with a tab is ignored.
     *
     * @param a {@code a[0]} is the dictionary file, read as UTF-8; every following argument is a headword
     * @throws Exception if {@code a} is empty or the file cannot be read
     */
    public static void main(String[] a) throws Exception {
        Map<String, String> m = new HashMap<>(1 << 21);
        try (BufferedReader br = Files.newBufferedReader(Paths.get(a[0]))) {
            String l;
            while ((l = br.readLine()) != null) {
                int t = l.indexOf('\t');
                if (t > 0) m.putIfAbsent(l.substring(0, t), l);
            }
        }
        for (int i = 1; i < a.length; i++) {
            String v = m.get(a[i]);
            System.out.println(a[i] + " => " + (v == null ? "(not found)" : v));
        }
        System.out.println("dict entries=" + m.size());
    }
}
