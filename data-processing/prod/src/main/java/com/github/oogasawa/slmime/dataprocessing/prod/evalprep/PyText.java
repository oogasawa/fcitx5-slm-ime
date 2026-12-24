package com.github.oogasawa.slmime.dataprocessing.prod.evalprep;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * Python-compatible text file I/O and string ordering, used by the evaluation preparation operations.
 *
 * <p>{@link com.github.oogasawa.slmime.dataprocessing.prod.DropEvalSentencesOp},
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.MakeCutTestsOp} and
 * {@link com.github.oogasawa.slmime.dataprocessing.prod.SplitEvalOp} use it. The static methods keep no state, so
 * they can be used from several threads; a {@link Lines} or a writer is for one thread.
 */
public final class PyText {
    /** Orders strings by code point, as Python sorts {@code str}. */
    public static final Comparator<String> CODE_POINT_ORDER = PyText::compareCodePoints;

    /** Not used; the class only has static methods. */
    private PyText() {
    }

    /**
     * Compares two strings by code point, as Python compares {@code str}.
     *
     * @param a the first string
     * @param b the second string
     * @return a negative, zero or positive number as {@code a} is before, equal to or after {@code b}
     */
    public static int compareCodePoints(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int ca = a.codePointAt(i);
            int cb = b.codePointAt(j);
            if (ca != cb) {
                return Integer.compare(ca, cb);
            }
            i += Character.charCount(ca);
            j += Character.charCount(cb);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    /**
     * Opens a file like Python's {@code open(path, "w", encoding="utf-8")} on Linux.
     *
     * @param path the file; it is created, or emptied if it exists
     * @return the writer, with a 65,536-char buffer; the caller closes it. Text that is not valid UTF-8 makes a
     *     write fail.
     * @throws IOException if the file cannot be opened
     */
    public static BufferedWriter create(Path path) throws IOException {
        CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(path), encoder), 1 << 16);
    }

    /**
     * Opens a file like Python's {@code open(path, encoding="utf-8")}: strict UTF-8, universal newlines.
     *
     * @param path the file
     * @return the line reader; the caller closes it
     * @throws IOException if the file cannot be opened
     */
    public static Lines open(Path path) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return new Lines(new BufferedReader(new InputStreamReader(Files.newInputStream(path), decoder), 1 << 16));
    }

    /**
     * Python's {@code line.rstrip("\n")}.
     *
     * @param s the string
     * @return the string without its trailing newlines
     */
    public static String rstripNewlines(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\n') {
            end--;
        }
        return s.substring(0, end);
    }

    /** Iterates lines as Python does in text mode: "\n", "\r\n" and "\r" end a line and are returned as "\n". */
    public static final class Lines implements AutoCloseable {
        /** The reader of the file; closed with this object. */
        private final BufferedReader reader;

        /**
         * Wraps a reader; closing this object closes the reader.
         *
         * @param reader the reader
         */
        Lines(BufferedReader reader) {
            this.reader = reader;
        }

        @Override
        public void close() throws IOException {
            reader.close();
        }

        /**
         * The next line including its "\n" (absent only on an unterminated last line), or null at the end.
         *
         * @return the line, or null at the end of the file
         * @throws IOException if the file cannot be read or is not valid UTF-8
         */
        public String next() throws IOException {
            StringBuilder sb = null;
            while (true) {
                int c = reader.read();
                if (c < 0) {
                    return sb == null ? null : sb.toString();
                }
                if (sb == null) {
                    sb = new StringBuilder();
                }
                if (c == '\n') {
                    return sb.append('\n').toString();
                }
                if (c == '\r') {
                    reader.mark(1);
                    int d = reader.read();
                    if (d != '\n' && d >= 0) {
                        reader.reset();
                    }
                    return sb.append('\n').toString();
                }
                sb.append((char) c);
            }
        }
    }
}
