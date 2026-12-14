package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Test helpers: the resources under compare-systems/ and the fake engines whose tables the Python generator also used. */
final class Res {
    private Res() {}

    static Path path(String name) {
        try {
            return Path.of(Res.class.getResource("/compare-systems/" + name).toURI());
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static String str(String name) {
        return path(name).toString();
    }

    static byte[] bytes(String name) throws IOException {
        return Files.readAllBytes(path(name));
    }

    /** Lines of a generated file, split on LF only. */
    static List<String> lines(String name) throws IOException {
        String t = new String(bytes(name), StandardCharsets.UTF_8);
        return List.of(t.split("\n", -1)).subList(0, t.endsWith("\n") ? t.split("\n", -1).length - 1 : t.split("\n", -1).length);
    }

    static Comparison.Converter table(String name) throws IOException {
        Map<String, String> t = new HashMap<>();
        for (String line : lines(name)) {
            String[] p = line.split("\t", 2);
            t.put(p[0], p[1]);
        }
        return kana -> t.getOrDefault(kana, kana);
    }

    static final class Out {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final PrintStream stream = new PrintStream(bytes, false, StandardCharsets.UTF_8);

        String text() {
            stream.flush();
            return bytes.toString(StandardCharsets.UTF_8);
        }
    }
}
