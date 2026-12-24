package com.github.oogasawa.slmime.dataprocessing.corpus;

import java.io.*;

/**
 * Prints the first characters of a bz2-compressed text file, to look at a real raw sample of a dump. It is a
 * command-line tool used by hand; no other class uses it, and it keeps no state.
 *
 * <p>Usage: {@code java -cp corpus-VERSION-shaded.jar com.github.oogasawa.slmime.dataprocessing.corpus.RawPeek file.bz2 6000}
 */
public class RawPeek {

    /** Makes an instance; it is not needed, because the class only has static methods and a command-line entry. */
    public RawPeek() {
    }
    /**
     * Writes the first characters of the decompressed file to the standard output, without a line break at the end.
     *
     * @param a {@code a[0]} is the .bz2 file, read as UTF-8; the optional {@code a[1]} is the number of characters
     *          (not bytes) to print, 4000 when it is missing; when the file is shorter, all of it is printed
     * @throws Exception if {@code a} is empty, {@code a[1]} is not a number or is negative, or the file cannot be read
     *                   or is not bz2
     */
    public static void main(String[] a) throws Exception {
        int n = a.length > 1 ? Integer.parseInt(a[1]) : 4000;
        try (Reader r = new InputStreamReader(
                new org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream(
                    new BufferedInputStream(new FileInputStream(a[0]))), "UTF-8")) {
            char[] buf = new char[n];
            int got = r.read(buf, 0, n);
            System.out.print(new String(buf, 0, Math.max(0, got)));
        }
    }
}
