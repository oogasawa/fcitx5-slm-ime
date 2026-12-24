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

/** Small helpers that reproduce the behaviour of the Python built-ins the compared programs use. */
public final class Py {
    private Py() {}

    /** The {@code cer} of eval_mozc.py / eval_anthy.py (character error rate by edit distance, per code point). */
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

    /** The code points of the string. */
    static int[] cps(String s) {
        return s.codePoints().toArray();
    }

    /** Python's {@code a / b} on ints. */
    static double div(long a, long b) {
        if (b == 0) {
            throw new ArithmeticException("ZeroDivisionError: division by zero");
        }
        return (double) a / (double) b;
    }

    /** The {@code edit_distance} of compare_systems.py: Levenshtein distance over code points. */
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

    /** Python's {@code f"{v:.Nf}"}: exact binary value, ties to even. */
    static String fixed(double v, int digits) {
        return new BigDecimal(v).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }

    /** True for the characters Python's {@code str.isspace()} accepts. */
    static boolean isSpace(int c) {
        return (c >= 0x09 && c <= 0x0D) || (c >= 0x1C && c <= 0x20) || c == 0x85 || c == 0xA0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F
                || c == 0x3000;
    }

    /** Python's {@code len(s)}: the number of code points. */
    static int len(String s) {
        return s.codePointCount(0, s.length());
    }

    /** Python's {@code f"{s:N}"} for a string: left-aligned, padded with spaces to N code points. */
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

    /** Python's {@code str.split(sep, 1)}; throws unless it gives two parts (as the unpacking {@code a, b = ...}). */
    static String[] split2(String line, String sep) {
        int i = line.indexOf(sep);
        if (i < 0) {
            throw new IllegalArgumentException("ValueError: not enough values to unpack (expected 2, got 1): " + line);
        }
        return new String[] {line.substring(0, i), line.substring(i + sep.length())};
    }

    /** Python's {@code str.strip()}. */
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
