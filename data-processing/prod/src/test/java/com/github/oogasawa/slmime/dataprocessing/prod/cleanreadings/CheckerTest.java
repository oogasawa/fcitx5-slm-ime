package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Expected verdicts come from running Anthy-dicts tools/bunsetsu_check.py on the same mini dictionaries. */
class CheckerTest {

    static Path resource(String name) throws Exception {
        return Path.of(CheckerTest.class.getResource("/clean-readings/" + name).toURI());
    }

    @Test
    void verdictsEqualThePythonOnes() throws Exception {
        Map<Integer, Set<Checker.Reading>> readings = Checker.loadReadings(resource("kanjidic2-mini.xml.gz"));
        Map<String, Set<String>> words = Checker.loadWords(resource("jmdict-mini.tsv"));
        List<String> lines = Files.readAllLines(resource("checker-cases.tsv"));
        assertTrue(lines.size() > 50);
        for (String line : lines) {
            String[] c = line.split("\t", -1);
            String verdict = Checker.readable(c[1], c[0], readings, words) ? "ok" : "ng";
            assertEquals(c[2], verdict, line);
        }
    }

    @Test
    void hiraganaAndKanjiRanges() {
        assertEquals("あいうゖヷ", Checker.hiragana("アイウヶヷ"));
        assertTrue(Checker.isKanji(0x20BB7));
        assertTrue(Checker.hasKanji("a𠮷"));
        assertEquals(false, Checker.isKanji(0x3134F + 1));
    }
}
