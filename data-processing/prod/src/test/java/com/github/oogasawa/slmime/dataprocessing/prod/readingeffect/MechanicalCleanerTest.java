package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MechanicalCleanerTest {

    private static void check(String text, String reading, String expected) {
        assertEquals(expected, MechanicalCleaner.clean(text, reading), text + " " + reading);
    }

    @Test
    void spacesKatakanaAndPunctuation() {
        check("ウィキは", "ウィキ は", "うぃきは");
        check("記号である。", "きごうである", "きごうである。");
        check("「意味する」", "いみする。", "「いみする」");
        check("記号、", "きごう", "きごう、");
        // a symbol that is read aloud is left as it is
        check("約50%", "やくごじゅっぱーせんと", "やく50ぱーせんと");
        check("漢字", "", "");
    }

    @Test
    void numbersAreWrittenAsInTheText() {
        check("2017年に", "にせんじゅうななねんに", "2017年に".replace("年に", "ねんに"));
        check("2017年", "にせんじゅうしちねん", "2017ねん");
        check("2017", "にーぜろいちなな", "2017");
        check("1,000円", "せんえん", "1,000えん");
        check("300本", "さんびゃっぽん", "さんびゃっぽん");
        check("1回", "いっかい", "1かい");
        check("第10回", "だいじゅっかい", "だい10かい");
        check("3.14は", "さんてんいちよんは", "3.14は");
        check("２０１７年", "2017ねん", "２０１７ねん");
        check("1月1日", "いちがつついたち", "1がつついたち");
        check("100000000円", "いちおくえん", "100000000えん");
    }

    @Test
    void irregularReadingsStay() {
        check("1人", "ひとり", "ひとり");
        check("2日", "ふつか", "ふつか");
        check("4日", "よっか", "よっか");
        check("14日", "じゅうよっか", "じゅうよっか");
        check("4人", "よにん", "4にん");
    }

    @Test
    void lettersAreWrittenAsInTheText() {
        check("NBAの", "えぬびーえーの", "NBAの");
        // only the punctuation at the start and the end is restored
        check("\"et\" の", "いーてぃー の", "\"etの");
        check("Wikipediaは", "うぃきぺでぃあは", "うぃきぺでぃあは");
        check("A4判", "えーよんばん", "A4ばん");
    }
}
