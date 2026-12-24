package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Small helpers that reproduce the behaviour of the Python built-ins the compared programs use.
 *
 * <p>{@link Comparison}, {@link EvalTsv} and the clients of the other systems use it so that the numbers and the text
 * they print are the same as those of the Python programs. All methods are static and keep no state, so any thread
 * may call them.
 */
public final class Py {
    /** Not instantiable: static helpers only. */
    private Py() {}

    /**
     * Computes the {@code cer} of eval_mozc.py / eval_anthy.py: the character error rate, the edit distance per code
     * point divided by the length of the reference.
     *
     * @param hypothesis the converted text
     * @param reference  the correct text
     * @return the rate, 0 or more; 0.0 if both are empty, 1.0 if only the reference is empty
     */
    static double cer(String hypothesis, String reference) {
        int[] h = cps(hypothesis);
        int[] r = cps(reference);
        int m = h.length;
        int n = r.length;
        if (n == 0) {
            return m == 0 ? 0.0 : 1.0;
        }
        int[] dp = new int[n + 1];
        for (int j = 0; j <= n; j++) {
            dp[j] = j;
        }
        for (int i = 1; i <= m; i++) {
            int[] prev = dp.clone();
            dp[0] = i;
            for (int j = 1; j <= n; j++) {
                dp[j] = h[i - 1] == r[j - 1] ? prev[j - 1] : 1 + Math.min(prev[j], Math.min(dp[j - 1], prev[j - 1]));
            }
        }
        return (double) dp[n] / (double) n;
    }

    /**
     * Returns the code points of a string.
     *
     * @param s the string
     * @return the code points in order
     */
    static int[] cps(String s) {
        return s.codePoints().toArray();
    }

    /**
     * Divides as Python's {@code a / b} on ints does.
     *
     * @param a the dividend
     * @param b the divisor
     * @return the quotient as a double
     * @throws ArithmeticException if {@code b} is 0, with the text of Python's {@code ZeroDivisionError}
     */
    static double div(long a, long b) {
        if (b == 0) {
            throw new ArithmeticException("ZeroDivisionError: division by zero");
        }
        return (double) a / (double) b;
    }

    /**
     * Computes the {@code edit_distance} of compare_systems.py: the Levenshtein distance over code points, where an
     * insertion, a deletion and a replacement each cost 1.
     *
     * @param a the first string
     * @param b the second string
     * @return the distance, 0 for equal strings
     */
    public static int editDistance(String a, String b) {
        int[] x = cps(a);
        int[] y = cps(b);
        int[] previous = new int[y.length + 1];
        for (int j = 0; j <= y.length; j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= x.length; i++) {
            int[] current = new int[y.length + 1];
            current[0] = i;
            for (int j = 1; j <= y.length; j++) {
                current[j] = Math.min(Math.min(previous[j] + 1, current[j - 1] + 1),
                        previous[j - 1] + (x[i - 1] != y[j - 1] ? 1 : 0));
            }
            previous = current;
        }
        return previous[y.length];
    }

    /**
     * Formats a number as Python's {@code f"{v:.Nf}"} does: the exact binary value of the double, rounded with ties to
     * even.
     *
     * @param v      the number; it must be finite
     * @param digits the number of digits after the decimal point, 0 or more
     * @return the text, without an exponent
     */
    static String fixed(double v, int digits) {
        return new BigDecimal(v).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }

    /**
     * Tells whether a character is whitespace as Python's {@code str.isspace()} does.
     *
     * @param c the character as a code point
     * @return true for whitespace
     */
    static boolean isSpace(int c) {
        return (c >= 0x09 && c <= 0x0D) || (c >= 0x1C && c <= 0x20) || c == 0x85 || c == 0xA0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F
                || c == 0x3000;
    }

    /**
     * Counts the characters as Python's {@code len(s)} does.
     *
     * @param s the string
     * @return the number of code points
     */
    static int len(String s) {
        return s.codePointCount(0, s.length());
    }

    /**
     * Pads a string as Python's {@code f"{s:N}"} does: left-aligned, padded with spaces to N code points.
     *
     * @param s     the string
     * @param width the number of code points to reach; a longer string is not cut
     * @return the padded string
     */
    static String padRight(String s, int width) {
        StringBuilder b = new StringBuilder(s);
        for (int i = len(s); i < width; i++) {
            b.append(' ');
        }
        return b.toString();
    }

    /**
     * Reads a text file like Python's {@code open(path, encoding="utf-8")} and iterates it with the trailing
     * newline removed: strict UTF-8, and "\r\n" and a lone "\r" count as line ends (universal newlines).
     *
     * @param path the file
     * @return the lines without line ends; empty for an empty file
     * @throws IOException if the file cannot be read, or is not valid UTF-8 (the message starts with
     *                     {@code UnicodeDecodeError})
     */
    static List<String> readLines(String path) throws IOException {
        byte[] bytes = Files.readAllBytes(Path.of(path));
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("UnicodeDecodeError: " + path + ": " + e, e);
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int nl = text.indexOf('\n', start);
            if (nl < 0) {
                lines.add(text.substring(start));
                break;
            }
            lines.add(text.substring(start, nl));
            start = nl + 1;
        }
        return lines;
    }

    /**
     * Splits at the first separator as Python's {@code str.split(sep, 1)} does; it throws unless the result has two
     * parts, as the unpacking {@code a, b = ...} does.
     *
     * @param line the text
     * @param sep  the separator, not empty
     * @return the part before and the part after the first separator
     * @throws IllegalArgumentException if the text has no separator, with the text of Python's {@code ValueError}
     */
    static String[] split2(String line, String sep) {
        int i = line.indexOf(sep);
        if (i < 0) {
            throw new IllegalArgumentException("ValueError: not enough values to unpack (expected 2, got 1): " + line);
        }
        return new String[] {line.substring(0, i), line.substring(i + sep.length())};
    }

    /**
     * Removes the whitespace at both ends as Python's {@code str.strip()} does.
     *
     * @param s the string
     * @return the string without leading and trailing whitespace
     */
    public static String strip(String s) {
        int b = 0;
        int e = s.length();
        while (b < e && isSpace(s.charAt(b))) {
            b++;
        }
        while (e > b && isSpace(s.charAt(e - 1))) {
            e--;
        }
        return s.substring(b, e);
    }
}
