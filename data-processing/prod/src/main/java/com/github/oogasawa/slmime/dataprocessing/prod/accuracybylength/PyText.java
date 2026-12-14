package com.github.oogasawa.slmime.dataprocessing.prod.accuracybylength;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** Python text-handling helpers used by accuracy-by-length. */
public final class PyText {

    private PyText() {
    }

    /**
     * Python {@code open(path, encoding="utf-8")} line iteration: strict UTF-8, universal newlines (\n, \r\n and \r
     * all end a line, and each is returned as "\n"). A last line without a terminator is returned as it is.
     */
    public static List<String> readLines(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("invalid UTF-8 in " + path, e);
        }
        List<String> lines = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                lines.add(cur.append('\n').toString());
                cur.setLength(0);
            } else if (c == '\r') {
                if (i + 1 < n && text.charAt(i + 1) == '\n') i++;
                lines.add(cur.append('\n').toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) lines.add(cur.toString());
        return lines;
    }

    /** Python {@code s.rstrip("\n")}. */
    public static String rstripNewline(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\n') end--;
        return s.substring(0, end);
    }

    /** Python {@code s.split(sep)} for one character. */
    public static String[] split(String s, char sep) {
        return s.split(java.util.regex.Pattern.quote(String.valueOf(sep)), -1);
    }

    /** Python {@code f"{s:>width}"}: width counted in code points. */
    public static String padLeft(String s, int width) {
        int len = s.codePointCount(0, s.length());
        return len >= width ? s : " ".repeat(width - len) + s;
    }

    /** Python {@code f"{s:width}"} for a str: left aligned, width counted in code points. */
    public static String padRight(String s, int width) {
        int len = s.codePointCount(0, s.length());
        return len >= width ? s : s + " ".repeat(width - len);
    }

    /** {@code compare_systems.fold}: NFKC, then the FOLD_TABLE translation. */
    public static String fold(String text) {
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(n.length());
        n.codePoints().forEach(cp -> {
            switch (cp) {
                case '『' -> sb.appendCodePoint('「');
                case '』' -> sb.appendCodePoint('」');
                case '，', ',' -> sb.appendCodePoint('、');
                case '．', '.' -> sb.appendCodePoint('。');
                case '〜', '～' -> sb.appendCodePoint('~');
                default -> sb.appendCodePoint(cp);
            }
        });
        return sb.toString();
    }
}
