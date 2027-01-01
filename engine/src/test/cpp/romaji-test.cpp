// Tests of the cursor of the reading (src/main/cpp/romaji.h). No fcitx5 is needed.
#include "romaji.h"

#include <cstdio>
#include <string>

using namespace llmime;

static int failures = 0;

static void check(const char *what, long got, long want) {
    if (got != want) {
        std::printf("FAIL %s: got %ld, want %ld\n", what, got, want);
        failures++;
    }
}

static void checkText(const char *what, const std::string &got, const std::string &want) {
    if (got != want) {
        std::printf("FAIL %s: got %s, want %s\n", what, got.c_str(), want.c_str());
        failures++;
    }
}

// The input without its English words found, as the reading is shown while typing (finished false) or converted (true)
static void checkReading(const std::string &typed, const std::string &want, bool finished = true) {
    checkText(typed.c_str(), romajiToHiragana(typed, finished), want);
}

// Numbers with their symbols
static void numbers() {
    checkReading("3.14", "3.14");
    checkReading("1,000", "1,000");
    checkReading("1,234,567", "1,234,567");
    checkReading("2027-01-01", "2027-01-01");
    checkReading("1/2", "1/2");
    checkReading("3,4nin", "3、4にん");
    checkReading("10,2000", "10、2000");
    checkReading("3.", "3。");
    checkReading("ko-hi-", "こーひー");
    checkReading("2-", "2ー");
    checkReading("3z/4banhoutou", "3・4ばんほうとう");
    checkReading("Az/Bdan", "A・Bだん");
    checkReading("UTF-8", "UTF-8");
    checkReading("UTF-", "UTFー");
    checkReading("TCP/IPno", "TCP/IPの");
    checkReading("NHK.", "NHK。");
    checkReading("a/i", "あ・い");
    check("3.14 left from end", movedByOneKana("3.14", 4, -1), 3);
    check("3.14 left from 2", movedByOneKana("3.14", 2, -1), 1);
    check("3.14 shown cursor", shownCursorBytes("3.14", 2), 2);
}

// English words kept as letters
static void words() {
    checkReading("printfde", "printfで");
    checkReading("printf", "printf");
    checkReading("testsuru", "testする");
    checkReading("testsworu", "testsをる");
    checkReading("koredetestwosuru", "これでtestをする");
    checkReading("pullrequestwo", "pullrequestを");
    checkReading("applewo", "appleを");
    checkReading("ssh-keygen", "ssh-keygen");
    checkReading("google.comni", "google.comに");
    checkReading("wwwdesu", "wwwです");
    checkReading("hellowo", "helloを");
    checkReading("Pythonde", "Pythonで");
    checkReading("GitHubni", "GitHubに");
    // what is Japanese stays Japanese, also where it holds the letters of a word
    checkReading("made", "まで");
    checkReading("node", "ので");
    checkReading("hatto", "はっと");
    checkReading("kitte", "きって");
    checkReading("fairu", "ふぁいる");
    checkReading("teli-", "てぃー");
    checkReading("nele", "ねぇ");
    checkReading("konnnani", "こんなに");
    checkReading("NHKno", "NHKの");
    checkReading("Asanto", "Aさんと");
    checkReading("Ban", "Bあん");
    checkReading("Websaito", "Webさいと");
    checkReading("100kmwo", "100kmを");
    checkReading("dsu", "dす");
    // while it is typed, the last letters wait for their kana
    checkReading("hat", "はt", false);
    checkReading("hat", "hat", true);
    checkReading("kak", "かk", false);
    checkReading("korehash", "これはsh", false);
    checkReading("printf", "printf", false);

    // the cursor goes through a word letter by letter
    check("printfde left from end", movedByOneKana("printfde", 8, -1), 6);
    check("printfde left from 6", movedByOneKana("printfde", 6, -1), 5);
    check("printfde right from 0", movedByOneKana("printfde", 0, +1), 1);
    check("printfde shown cursor at 3", shownCursorBytes("printfde", 3), 3);
    check("printfde shown cursor at end", shownCursorBytes("printfde", 8), 9);

    // a word that is all kana is a candidate
    checkText("makewo", englishCandidate("makewo", 0, 9), "makeを");
    checkText("korewomakede", englishCandidate("korewomakede", 9, 18), "makeで");
    checkText("aida", englishCandidate("aida", 0, 9), "");
    checkText("not before other kana", englishCandidate("shinshutsu", 0, 15), "");
    checkText("not at the start", englishCandidate("korewomakede", 6, 18), "");
}

int main(int argc, char **argv) {
    // a doubled consonant is っ; doubled digits and punctuation stay as they are
    checkText("kitte", romajiToHiragana("kitte"), "きって");
    checkText("400sai", romajiToHiragana("400sai"), "400さい");
    checkText("1000", romajiToHiragana("1000"), "1000");
    checkText("..", romajiToHiragana(".."), "。。");

    // kaki shows かき; the borders are 0, 2 and 4
    check("kaki left from end", movedByOneKana("kaki", 4, -1), 2);
    check("kaki left from 2", movedByOneKana("kaki", 2, -1), 0);
    check("kaki left from 0", movedByOneKana("kaki", 0, -1), 0);
    check("kaki right from 0", movedByOneKana("kaki", 0, +1), 2);
    check("kaki right from 2", movedByOneKana("kaki", 2, +1), 4);
    check("kaki right from end", movedByOneKana("kaki", 4, +1), 4);

    // a letter that waits for its vowel: "kak" shows かk
    check("kak left from end", movedByOneKana("kak", 3, -1), 2);
    check("kak right from 2", movedByOneKana("kak", 2, +1), 3);

    // sha is one kana unit (しゃ); nn is ん
    check("sha right", movedByOneKana("sha", 0, +1), 3);
    check("nn right", movedByOneKana("nn", 0, +1), 2);

    // a character that is not romaji stays as it is
    check("a1b right 0", movedByOneKana("a1b", 0, +1), 1);
    check("a1b right 1", movedByOneKana("a1b", 1, +1), 2);
    check("a1b right 2", movedByOneKana("a1b", 2, +1), 3);

    // where the cursor is shown, in bytes of the shown text (one hiragana is three bytes)
    // a doubled consonant: the first letter is a っ and ends at a border of its own (the k|ka of kka)
    check("kka right from 0", movedByOneKana("kka", 0, +1), 1);
    check("kka right from 1", movedByOneKana("kka", 1, +1), 3);
    check("kka left from end", movedByOneKana("kka", 3, -1), 1);
    check("kka left from 1", movedByOneKana("kka", 1, -1), 0);
    check("kka shown cursor at 1", shownCursorBytes("kka", 1), 3);
    check("kka shown cursor at 2", shownCursorBytes("kka", 2), 3);
    check("kkka right from 1", movedByOneKana("kkka", 1, +1), 2);
    check("kakka right from 2", movedByOneKana("kakka", 2, +1), 3);

    check("shown cursor at 0", shownCursorBytes("kaki", 0), 0);
    check("shown cursor at 2", shownCursorBytes("kaki", 2), 3);
    check("shown cursor at 4", shownCursorBytes("kaki", 4), 6);
    check("shown cursor inside ka", shownCursorBytes("kaki", 1), 0);
    check("shown cursor inside ki", shownCursorBytes("kaki", 3), 3);
    check("shown cursor of pending k at end", shownCursorBytes("kak", 3), 4);

    numbers();
    if (argc > 1) {
        const std::string dir = argv[1];
        check("the words are read", englishWords().load(dir + "/english-words.txt") &&
                                        englishWords().load(dir + "/computing-words.txt"), 1);
        words();
        numbers();
    }

    if (failures == 0) {
        std::printf("romaji-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
