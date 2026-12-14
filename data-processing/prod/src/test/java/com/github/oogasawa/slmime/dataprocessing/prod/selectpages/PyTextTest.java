package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PyTextTest {

    @Test
    void whitespaceIsThatOfPythonForEveryCodePoint() throws IOException {
        Set<Integer> python = new HashSet<>();
        for (String h : Files.readString(TestFiles.resource("py_space_codepoints.txt")).trim().split(" ")) {
            python.add(Integer.parseInt(h, 16));
        }
        for (int c = 0; c <= 0x10FFFF; c++) {
            assertEquals(python.contains(c), PyText.isSpace(c), "U+" + Integer.toHexString(c));
        }
        // the two that differ from Java: U+00A0 and U+3000 are spaces for Python, U+001C is one as well
        assertEquals("a", PyText.strip("　 a \u0085 "));
        assertTrue(PyText.strip("​x​").length() == 3, "the zero width space is not whitespace");
    }

    @Test
    void floatReprIsThatOfPython() throws IOException {
        int n = 0;
        for (String line : Files.readAllLines(TestFiles.resource("py_float_repr.tsv"))) {
            String[] f = line.split("\t");
            double d = Double.longBitsToDouble(Long.parseLong(f[0]));
            assertEquals(f[1], PyText.repr(d), "bits " + f[0]);
            n++;
        }
        assertTrue(n > 200);
    }

    @Test
    void orderIsByCodePoint() throws IOException {
        JsonNode j = new ObjectMapper().readTree(TestFiles.resource("py_sorted.json").toFile());
        List<String> in = new ArrayList<>();
        j.get("input").forEach(x -> in.add(x.asText()));
        List<String> expected = new ArrayList<>();
        j.get("sorted").forEach(x -> expected.add(x.asText()));
        List<String> sorted = new ArrayList<>(in);
        sorted.sort(PyText::compare);
        assertEquals(expected, sorted);
        // String.compareTo puts a surrogate pair (U+10000) before U+FF5E; by code point it comes after
        assertTrue("\ud800\udc00".compareTo("\uff5e") < 0);
        assertTrue(PyText.compare("\uff5e", "\ud800\udc00") < 0);
    }

    @Test
    void linesUseUniversalNewlinesAndKeepTheLineFeed() {
        assertEquals(Arrays.asList("a\n", "b\n", "c\n", "d"), PyText.linesOf("a\r\nb\rc\nd"));
        assertEquals(Arrays.asList("\n", "\n"), PyText.linesOf("\r\r"));
        assertEquals(Arrays.asList("x y\n"), PyText.linesOf("x y\n"));
        assertEquals(Arrays.asList(), PyText.linesOf(""));
    }

    @Test
    void splitKeepsEmptyFields() {
        assertEquals(Arrays.asList("", "a", "", "b", ""), PyText.split("\ta\t\tb\t", "\t"));
        assertEquals(Arrays.asList(""), PyText.split("", "\t"));
    }

    @Test
    void lengthCountsCodePoints() {
        assertEquals(2, PyText.len("a𠮷"));
    }
}
