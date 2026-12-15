package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReadingCheckTest {

    /** Words as Sudachi gives them, for the texts of these tests: a fixed list of words and their readings, the
     *  rest one character at a time. */
    private static final Map<String, String> DICTIONARY = Map.of(
            "以上", "いじょう", "打っ", "うっ", "計画", "けいかく", "日本", "にほん", "面倒", "めんどう",
            "歴史", "れきし", "起こっ", "おこっ", "今", "いま");

    private static List<ReadingCheck.Word> words(String text) {
        List<ReadingCheck.Word> out = new ArrayList<>();
        int i = 0;
        outer:
        while (i < text.length()) {
            for (var e : DICTIONARY.entrySet()) {
                if (text.startsWith(e.getKey(), i)) {
                    out.add(new ReadingCheck.Word(e.getKey(), e.getValue()));
                    i += e.getKey().length();
                    continue outer;
                }
            }
            out.add(new ReadingCheck.Word(text.substring(i, i + 1), ""));
            i++;
        }
        return out;
    }

    private final ReadingCheck withWords = new ReadingCheck(ReadingCheckTest::words);
    private final ReadingCheck kanaOnly = new ReadingCheck(null);

    @Test
    void aKanaWrittenTwiceAfterAWordIsAFault() {
        // seen: いじょううったら gave 以上ううったら
        assertFalse(withWords.follows("いじょううったら", "以上ううったら"));
        assertTrue(withWords.follows("いじょううったら", "以上打ったら"));
        assertTrue(withWords.follows("いじょううったら", "以上|うったら"));
    }

    @Test
    void aTypedKanaThatAWordTakesBesideItsReadingIsAFault() {
        // seen: はりまんけいかく gave ハリマ計画
        assertFalse(withWords.follows("はりまんけいかく", "ハリマ計画"));
        assertTrue(withWords.follows("はりまんけいかく", "ハリマン計画"));
    }

    @Test
    void aWordReadOtherwiseThanItsDictionaryReadingIsNoFault() {
        assertTrue(withWords.follows("にっぽんのれきし", "日本の歴史"));
        // cut short, but what it lacks is not written after it
        assertTrue(withWords.follows("めんどくさい", "面倒くさい"));
    }

    @Test
    void aKanaOtherThanTypedIsAFaultEvenWithoutWords() {
        assertFalse(kanaOnly.follows("いまちょうどおこった", "今ちょうと起こった"));
        assertTrue(kanaOnly.follows("いまちょうどおこった", "今ちょうど起こった"));
    }

    @Test
    void aPartOfTheReadingLeftOutIsAFault() {
        // seen: the middle of a long reading left out
        assertFalse(kanaOnly.follows("しゅっぱんはえどじだいをだいひょうするビジネスのひとつであり",
                "しゅっぱんはえどじだいをだいひょうするであり"));
    }

    @Test
    void symbolsAndLettersThatWereNotTypedAreNotJudged() {
        assertTrue(kanaOnly.follows("てん", "・"));
        assertTrue(kanaOnly.follows("えーあい", "AI"));
        assertTrue(kanaOnly.follows("ひともじ", "1文字"));
        // typed digits are compared like kana
        assertTrue(withWords.follows("20もじいじょう", "20文字以上"));
    }

    @Test
    void noneLetsEverythingPass() {
        assertTrue(ReadingCheck.NONE.follows("いじょううったら", "以上ううったら"));
    }
}
