package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * The small pieces of Python text handling that the two programs rely on, written so that they behave as in Python.
 *
 * <p>The classes of this package use it so that the Java output is byte for byte the output of the Python programs.
 * All methods are static and keep no state, so they may be called from any thread.
 */
public final class PyText {
    /** Not instantiable: static helpers only. */
    private PyText() {
    }

    /**
     * Orders strings by code point, as Python does ({@code String.compareTo} orders by UTF-16 unit).
     *
     * @param a the first string
     * @param b the second string
     * @return a negative number if {@code a} is smaller, 0 if the strings are equal, a positive number if it is larger
     */
    public static int compare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i);
            int y = b.codePointAt(j);
            if (x != y) {
                return Integer.compare(x, y);
            }
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    }

    /**
     * Decodes UTF-8 strictly.
     *
     * @param bytes the encoded text
     * @return the text
     * @throws CharacterCodingException if the bytes are not valid UTF-8
     */
    public static String decodeUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }

    /**
     * Encodes UTF-8 strictly.
     *
     * @param s the text
     * @return the bytes
     * @throws CharacterCodingException if the text has a lone surrogate, as in Python
     */
    public static byte[] encodeUtf8(String s) throws CharacterCodingException {
        ByteBuffer b = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(s));
        byte[] out = new byte[b.remaining()];
        b.get(out);
        return out;
    }

    /**
     * Computes {@code int.from_bytes(hashlib.md5(s.encode("utf-8")).digest()[:8], "big")} as a signed long; it is used
     * as a key of a set of sentences, so only equality matters and the sign does not.
     *
     * @param s the text
     * @return the first 8 bytes of the MD5 digest of the UTF-8 bytes, as a number
     * @throws IllegalStateException if the text has a lone surrogate or MD5 is not available
     */
    public static long hash8(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(encodeUtf8(s));
            long v = 0;
            for (int i = 0; i < 8; i++) {
                v = (v << 8) | (d[i] & 0xFF);
            }
            return v;
        } catch (java.security.NoSuchAlgorithmException | CharacterCodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Tells whether a character is whitespace as {@code str.isspace()} of Python does; the set differs from Java's.
     *
     * @param c the character as a code point
     * @return true for whitespace
     */
    public static boolean isSpace(int c) {
        return (c >= 0x09 && c <= 0x0D) || (c >= 0x1C && c <= 0x20) || c == 0x85 || c == 0xA0 || c == 0x1680
                || (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F
                || c == 0x3000;
    }

    /**
     * Counts the characters as {@code len(s)} of Python does.
     *
     * @param s the text
     * @return the number of code points
     */
    public static int len(String s) {
        return s.codePointCount(0, s.length());
    }

    /**
     * Splits decoded text into lines with universal newlines: {@code \r\n} and {@code \r} become {@code \n}, and each
     * line keeps its {@code \n} except a last line that has none.
     *
     * @param text the text
     * @return the lines; empty for an empty text
     */
    public static List<String> linesOf(String text) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                if (i + 1 < n && text.charAt(i + 1) == '\n') {
                    i++;
                }
                c = '\n';
            }
            line.append(c);
            if (c == '\n') {
                lines.add(line.toString());
                line.setLength(0);
            }
        }
        if (line.length() > 0) {
            lines.add(line.toString());
        }
        return lines;
    }

    /**
     * The lines of a file as Python's {@code for line in open(path, encoding="utf-8")} yields them: universal
     * newlines ({@code \r\n} and {@code \r} become {@code \n}) and every line keeps its {@code \n} except a last
     * line that has none.
     *
     * @param path the file
     * @return the lines; empty for an empty file
     * @throws IOException if the file cannot be read, or is not valid UTF-8 (as in Python)
     */
    public static List<String> readLines(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        return linesOf(decodeUtf8(bytes));
    }

    /**
     * Writes a number as {@code repr(float)} of Python does: the shortest digits that read back the same, and Python's
     * choice between the fixed and the exponent form. The fixed form is used for a decimal exponent above -4 and up
     * to 16; the exponent has at least two digits.
     *
     * @param d the number
     * @return the text, for example {@code 0.1}, {@code 1e+16}, {@code 5e-324}, {@code nan} or {@code -inf}
     */
    public static String repr(double d) {
        if (Double.isNaN(d)) {
            return "nan";
        }
        if (Double.isInfinite(d)) {
            return d > 0 ? "inf" : "-inf";
        }
        if (d == 0) {
            return (1 / d < 0) ? "-0.0" : "0.0";
        }
        // Double.toString gives the shortest digits that round-trip since JDK 19.
        BigDecimal bd = new BigDecimal(Double.toString(Math.abs(d))).stripTrailingZeros();
        // Double.toString may give two digits where one is enough; Python's repr uses one (5e-324, not 4.9e-324)
        if (bd.precision() == 2) {
            BigDecimal one = bd.round(new java.math.MathContext(1, java.math.RoundingMode.HALF_EVEN));
            if (one.doubleValue() == Math.abs(d)) {
                bd = one.stripTrailingZeros();
            }
        }
        String digits = bd.unscaledValue().toString();
        int decpt = digits.length() - bd.scale();   // value = 0.DIGITS * 10^decpt
        StringBuilder sb = new StringBuilder();
        if (d < 0) {
            sb.append('-');
        }
        if (decpt > -4 && decpt <= 16) {
            if (decpt <= 0) {
                sb.append("0.");
                sb.append("0".repeat(-decpt)).append(digits);
            } else if (decpt >= digits.length()) {
                sb.append(digits).append("0".repeat(decpt - digits.length())).append(".0");
            } else {
                sb.append(digits, 0, decpt).append('.').append(digits, decpt, digits.length());
            }
        } else {
            sb.append(digits.charAt(0));
            if (digits.length() > 1) {
                sb.append('.').append(digits, 1, digits.length());
            }
            int exp = decpt - 1;
            sb.append('e').append(exp < 0 ? '-' : '+');
            String e = Integer.toString(Math.abs(exp));
            if (e.length() < 2) {
                sb.append('0');
            }
            sb.append(e);
        }
        return sb.toString();
    }

    /**
     * Removes the {@code \n} characters at the end, as {@code str.rstrip("\n")} does.
     *
     * @param s the text
     * @return the text without its trailing {@code \n}
     */
    public static String rstripNewlines(String s) {
        int b = s.length();
        while (b > 0 && s.charAt(b - 1) == '\n') {
            b--;
        }
        return s.substring(0, b);
    }

    /**
     * Splits a text as {@code str.split(sep)} of Python does: empty fields are kept.
     *
     * @param s   the text
     * @param sep the separator, not empty
     * @return the fields; one field, the whole text, if it has no separator
     */
    public static List<String> split(String s, String sep) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        while (true) {
            int at = s.indexOf(sep, from);
            if (at < 0) {
                parts.add(s.substring(from));
                return parts;
            }
            parts.add(s.substring(from, at));
            from = at + sep.length();
        }
    }

    /**
     * Removes the whitespace at both ends as {@code str.strip()} does; whitespace is as in {@link #isSpace}.
     *
     * @param s the text
     * @return the text without leading and trailing whitespace
     */
    public static String strip(String s) {
        int a = 0;
        int b = s.length();
        while (a < b && isSpace(s.charAt(a))) {
            a++;
        }
        while (b > a && isSpace(s.charAt(b - 1))) {
            b--;
        }
        return s.substring(a, b);
    }
}
