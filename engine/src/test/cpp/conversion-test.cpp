// Tests of the conversion without the model: the reading of every bunsetsu, the characters at the end of a reading put
// back, and the candidates of Anthy (skipped when Anthy cannot be started). They are tests of the Java conversion
// server of version 1, moved to C++.
#include "conversion/candidate-source.h"
#include "conversion/converter.h"
#include "conversion/reading-aligner.h"
#include "conversion/text.h"

#include <cstdio>
#include <string>
#include <vector>

using namespace llmime::conversion;

static int failures = 0;

static std::string joined(const std::vector<std::u32string> &parts) {
    std::string s;
    for (size_t i = 0; i < parts.size(); i++) {
        s += (i ? "|" : "") + toU8(parts[i]);
    }
    return s;
}

static void check(const char *what, const std::string &got, const std::string &want) {
    if (got != want) {
        std::printf("FAIL %s: got \"%s\", want \"%s\"\n", what, got.c_str(), want.c_str());
        failures++;
    }
}

static void check(const char *what, bool ok) {
    if (!ok) {
        std::printf("FAIL %s\n", what);
        failures++;
    }
}

static void readingAligner() {
    check("kana of the output fix the boundaries",
          joined(alignReadings(U"きかいがくしゅうのあるごりずむ", {U"機械学習", U"の", U"アルゴリズム"})),
          "きかいがくしゅう|の|あるごりずむ");
    check("particles after nouns stay with their bunsetsu",
          joined(alignReadings(U"げんだいのふぉんとでも、", {U"現代の", U"フォントでも、"})), "げんだいの|ふぉんとでも、");
    check("digits and brackets match themselves",
          joined(alignReadings(U"2022ねん（れいわ4ねん）8がつ", {U"2022年（令和4年）", U"8月"})),
          "2022ねん（れいわ4ねん）|8がつ");
    check("okurigana separates kanji runs", joined(alignReadings(U"おこなわれたしけん", {U"行われた", U"試験"})),
          "おこなわれた|しけん");
    check("a single bunsetsu takes the whole reading", joined(alignReadings(U"きかいがくしゅう", {U"機械学習"})),
          "きかいがくしゅう");
    check("a kanji beyond U+FFFF takes its reading",
          joined(alignReadings(U"こどもをしかる", {U"子供を", U"𠮟る"})), "こどもを|しかる");
    check("a kanji beyond U+FFFF at the start",
          joined(alignReadings(U"ほっけをやいてたべる", {U"𩸽を", U"焼いて", U"食べる"})), "ほっけを|やいて|たべる");
    auto pieces = alignReadings(U"ええとこれはまったくちがうよみのもじれつ", {U"全然", U"別の", U"文章", U"です", U"ね"});
    std::u32string all;
    for (auto &p : pieces) all += p;
    check("the readings always join back to the typed text", all == U"ええとこれはまったくちがうよみのもじれつ");
    check("the readings are as many as the bunsetsu", pieces.size() == 5);
    check("when nothing fits the reading is cut in proportion",
          joined(alignReadings(U"あいうえおかきくけこ", {U"ABCDE", U"FGHIJ"})), "あいうえお|かきくけこ");
}

static void coveredEnds() {
    check("the left-out end is copied back", toU8(covered(U"せいどがよ", U"精度が")), "精度がよ");
    check("the left-out kana after a particle", toU8(covered(U"きかいがくしゅうのあ", U"機械学習の")), "機械学習のあ");
    check("after katakana", toU8(covered(U"もでるをで", U"モデルを")), "モデルをで");
    check("two kana", toU8(covered(U"をでぷろいしました", U"をでプロイしまし")), "をでプロイしました");
    check("an answer that follows the whole reading is left alone", toU8(covered(U"せいどが", U"精度が")), "精度が");
    check("倍は", toU8(covered(U"ばいは", U"倍は")), "倍は");
    check("katakana", toU8(covered(U"あるごりずむ", U"アルゴリズム")), "アルゴリズム");
    check("after a kanji beyond U+FFFF", toU8(covered(U"ほっけをやく", U"𩸽を")), "𩸽をやく");
    check("kanji only", toU8(covered(U"しゃかいほしょう", U"社会保障")), "社会保障");
    check("an answer with letters is not checked", toU8(covered(U"えーあい", U"AI")), "AI");
    check("digits", toU8(covered(U"さんてんごばい", U"3.5倍")), "3.5倍");
}

static void smallKana() {
    check("a small kana after a kanji is stray", hasStraySmallKana(U"気死ゃ") && hasStraySmallKana(U"ゃ"));
    check("a small kana after a kana is not", !hasStraySmallKana(U"記者") && !hasStraySmallKana(U"きしゃ") &&
                                                  !hasStraySmallKana(U"ジャズ") && !hasStraySmallKana(U"言った"));
    check("the middle dot carries no small kana", hasStraySmallKana(U"ア・ァ"));
}

static void anthy() {
    std::unique_ptr<AnthyCandidates> source;
    try {
        source = std::make_unique<AnthyCandidates>();
    } catch (const std::exception &e) {
        std::printf("skipped the Anthy tests: %s\n", e.what());
        return;
    }
    auto kyou = source->candidates(U"きょうは", 8);
    check("a reading of several words is offered as one bunsetsu", !kyou.empty() && kyou[0] == U"今日は");
    bool hasReading = false;
    for (auto &c : kyou) hasReading = hasReading || c == U"きょうは";
    check("the reading itself is among the candidates", hasReading);
    auto tenki = source->candidates(U"いいてんきですね", 8);
    check("the first candidate is Anthy's own conversion of several words",
          !tenki.empty() && tenki[0].find(U"天気") != std::u32string::npos);
    check("the limit is kept", source->candidates(U"きょうは", 3).size() <= 3);
    bool allLong = true;
    for (auto &c : source->candidates(U"きかいがくしゅうのあるごりずむ", 5)) allLong = allLong && c.size() >= 5;
    check("a long reading stays one bunsetsu", allLong);
    check("a date of eight digits has candidates", !source->candidates(U"20261225", 5).empty());
    // Anthy itself does not come back from these within 40 s
    check("a long run of digits is not given to Anthy", source->candidates(U"4111111111111111", 5).empty());
    check("nor one of full-width digits in a sentence", source->candidates(U"ばんごうは１２３４５６７８９０１２３です", 5).empty());
    check("an empty reading gives nothing", source->candidates(U"", 5).empty());
    auto kisha = source->candidates(U"きしゃ", 60);
    bool noStray = true;
    for (auto &c : kisha) noStray = noStray && !hasStraySmallKana(c);
    check("no candidate keeps a small kana its kanji cut off", noStray && !kisha.empty() && kisha[0] == U"記者");
}

// A typed "|" is a character of the reading, not a division between bunsetsu
static void typedBars() {
    // A model that answers with the reading itself
    auto same = [](const std::u32string &reading, const std::u32string &) { return reading; };
    for (const char32_t *reading : {U"あい|うえ", U"|あい", U"あい||", U"|"}) {
        std::u32string all;
        for (auto &s : modelSegments(reading, translateKeepingBars(reading, U"", same))) all += s;
        check("the typed sign stays in the conversion", toU8(all), toU8(reading));
    }
    auto segments = modelSegments(U"あい|うえ", translateKeepingBars(U"あい|うえ", U"", same));
    check("the typed sign keeps its own reading", joined(alignReadings(U"あい|うえ", segments)), "あい|||うえ");
}

// A bunsetsu without a reading could not be edited or converted again: it is joined to its neighbour
static void noEmptyReading() {
    const std::u32string reading = U"あいうえおかきく";
    for (const std::vector<std::u32string> &texts : {std::vector<std::u32string>{U"A", U"BCDEFGHIJKLMNOPQRSTU"},
                                                    std::vector<std::u32string>{U"BCDEFGHIJKLMNOPQRSTU", U"A"}}) {
        std::u32string readings, joinedTexts;
        for (const ReadText &part : readTexts(reading, texts)) {
            check("each bunsetsu has a reading", !part.reading.empty());
            readings += part.reading;
            joinedTexts += part.text;
        }
        check("the readings are the typed text", toU8(readings), toU8(reading));
        check("the texts are those of the answer", toU8(joinedTexts), toU8(texts[0] + texts[1]));
    }
}

// The model loses count of a digit typed many times in a row; the answers here are ones it gave
static void digitsAsTyped() {
    check("a digit too many", toU8(typedDigits(U"4111111111111111", U"41111111111111111")), "4111111111111111");
    check("a digit too few", toU8(typedDigits(U"1000000000えん", U"100000000|円")), "1000000000|円");
    check("in a sentence", toU8(typedDigits(U"ばんごうは4000000000000です", U"番号は|400000000000000|です")),
          "番号は|4000000000000|です");
    check("a border inside the number goes", toU8(typedDigits(U"5999999", U"59999|999")), "5999999");
    check("only the wrong one of two numbers",
          toU8(typedDigits(U"12にんに1000000えん", U"１２人に|10000000円")), "１２人に|1000000円");
    check("full-width digits as they were typed", toU8(typedDigits(U"１００００００えん", U"１０００００００|円")),
          "１００００００|円");
    check("the right digits keep the width of the answer", toU8(typedDigits(U"2022ねん", U"２０２２年")), "２０２２年");
    check("the right digits keep the border", toU8(typedDigits(U"49329341136", U"493|2934|1136")), "493|2934|1136");
    check("digits written for kana", toU8(typedDigits(U"さんがつ5にち", U"３月|5日")), "３月|5日");
    check("digits written for kana beside a kanji numeral", toU8(typedDigits(U"さんがつ5にち", U"３月|五日")),
          "３月|五日");
    check("a word of the user dictionary", toU8(typedDigits(U"でんわ1", U"09012345678")), "09012345678");
    check("no digits", toU8(typedDigits(U"きょうは", U"今日は")), "今日は");
    check("an empty answer", toU8(typedDigits(U"100", U"")), "");
}

int main() {
    noEmptyReading();
    typedBars();
    readingAligner();
    coveredEnds();
    digitsAsTyped();
    smallKana();
    anthy();
    if (failures == 0) {
        std::printf("conversion-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
