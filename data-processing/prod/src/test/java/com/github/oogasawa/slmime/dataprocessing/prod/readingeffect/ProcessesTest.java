package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Checker.Reading;
import com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings.Segmenter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProcessesTest {

    private static final Processes.Dictionaries DICTIONARIES = Processes.Dictionaries.of(
            Map.of((int) '市', Set.of(new Reading("し", "word"), new Reading("いち", "word")),
                    (int) '書', Set.of(new Reading("しょ", "word"))),
            Map.of("市場", Set.of("いちば", "しじょう")),
            Map.of((int) '書', Set.of(new Reading("か", "kun"), new Reading("しょ", "on")),
                    (int) '市', Set.of(new Reading("し", "on")), (int) '場', Set.of(new Reading("ば", "kun")),
                    (int) '鷗', Set.of(new Reading("おう", "on"))));

    /** Reads every sentence as one word with a fixed reading. */
    private static Processes processes(String sudachi) {
        Segmenter segmenter = sentence -> List.of(new Segmenter.Token(0, sentence.length(), sentence, sudachi));
        return new Processes(DICTIONARIES, segmenter);
    }

    private static Sentence sentence(String text, String gemma, String qwen) {
        int n = text.split("\\|").length;
        return new Sentence(1, List.of(text.split("\\|")), Sentence.Reading.of(gemma, n), Sentence.Reading.of(qwen, n));
    }

    @Test
    void jmdictReplacesTheReadingItCannotMake() {
        Sentence s = processes("").jmdict(sentence("市場の|市場", "いちばの|しじょう", "いちじょうの|いちば"));
        assertEquals("いちばの|しじょう", s.gemma().joined());
        // both readings of the second bunsetsu are in JMdict, so they stay
        assertEquals("いちばの|いちば", s.qwen().joined());
    }

    @Test
    void kanjidicIsAskedOnlyWhereJmdictMadeNeitherReading() {
        Sentence s = processes("").jmdict(sentence("書いた", "かいた", "かくいた"));
        assertEquals("かくいた", s.qwen().joined());
        assertEquals("かいた", processes("").kanjidic(s).qwen().joined());
        Sentence both = sentence("市", "いち", "し");
        assertEquals("し", processes("").kanjidic(both).qwen().joined());
    }

    @Test
    void coveredNeedsEveryKanjiInAHeadword() {
        assertTrue(processes("").covered("市場の"));
        assertTrue(processes("").covered("市々"));
        assertFalse(processes("").covered("鷗の"));
    }

    @Test
    void sudachiReplacesOnlyTheReadingThatCannotBeMade() {
        Sentence s = processes("イチバ").sudachi(sentence("市場", "まちば", "しじょう"));
        assertEquals("いちば", s.gemma().joined());
        assertEquals("しじょう", s.qwen().joined());
    }

    @Test
    void aSentenceWithAnEmptyReadingIsOneRow() {
        Sentence s = processes("").mechanical(sentence("市場の|市場", "", "イチバノ|イチバ"));
        assertEquals(List.of("1\t1-2\t市場の|市場\t\tいちばの|いちば"), s.rows());
        assertEquals(2, processes("").mechanical(sentence("市場の|市場", "あ|い", "う|え")).rows().size());
    }
}
