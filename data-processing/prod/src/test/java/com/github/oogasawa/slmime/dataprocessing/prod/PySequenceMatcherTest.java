package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Compares the port with opcodes recorded from CPython 3.12 difflib (resources accuracy-by-length/cases*.tsv). */
class PySequenceMatcherTest {

    static List<Integer> cps(String hex) {
        List<Integer> out = new ArrayList<>();
        if (!hex.isEmpty()) for (String h : hex.split(" ")) out.add(Integer.parseInt(h, 16));
        return out;
    }

    static String ops(List<PySequenceMatcher.Opcode> l) {
        return l.stream().map(PySequenceMatcher.Opcode::toString).collect(Collectors.joining(";"));
    }

    static List<String[]> load(String name) throws Exception {
        List<String[]> rows = new ArrayList<>();
        try (InputStream in = PySequenceMatcherTest.class.getResourceAsStream("/accuracy-by-length/" + name);
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) rows.add(line.split("\t", -1));
        }
        return rows;
    }

    @Test
    void opcodesMatchPythonOnStrings() throws Exception {
        List<String[]> rows = load("cases.tsv");
        assertTrue(rows.size() > 700);
        int i = 0;
        for (String[] row : rows) {
            String a = new String(cps(row[0]).stream().mapToInt(x -> x).toArray(), 0, cps(row[0]).size());
            String b = new String(cps(row[1]).stream().mapToInt(x -> x).toArray(), 0, cps(row[1]).size());
            assertEquals(row[2], ops(PySequenceMatcher.ofStrings(a, b, false).getOpcodes()), "case " + i);
            i++;
        }
    }

    @Test
    void opcodesMatchPythonOnLists() throws Exception {
        for (String[] row : load("cases.tsv")) {
            PySequenceMatcher<Integer> m = new PySequenceMatcher<>(null, cps(row[0]), cps(row[1]), false);
            assertEquals(row[2], ops(m.getOpcodes()));
        }
    }

    @Test
    void autojunkAndIsjunkMatchPython() throws Exception {
        for (String[] row : load("cases-junk.tsv")) {
            assertEquals(row[2], ops(new PySequenceMatcher<Integer>(null, cps(row[0]), cps(row[1]), true).getOpcodes()));
            assertEquals(row[3], ops(new PySequenceMatcher<Integer>(c -> c == ' ', cps(row[0]), cps(row[1]), true).getOpcodes()));
        }
    }

    @Test
    void supplementaryCharactersCountOnce() {
        // two different emoji: one replace of one code point, not two UTF-16 units
        assertEquals("equal,0,1,0,1;replace,1,2,1,2;equal,2,3,2,3",
                ops(PySequenceMatcher.ofStrings("あ😀い", "あ😁い", false).getOpcodes()));
    }
}
