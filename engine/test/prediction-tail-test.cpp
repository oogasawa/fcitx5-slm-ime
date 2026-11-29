// Tests of the logic of the predictions (src/prediction-tail.h). No fcitx5 is needed.
#include "prediction-tail.h"

#include <cstdio>
#include <string>
#include <vector>

using namespace llmime;

static int failures = 0;

static void check(const char *what, const std::string &got, const std::string &want) {
    if (got != want) {
        std::printf("FAIL %s: got [%s], want [%s]\n", what, got.c_str(), want.c_str());
        failures++;
    }
}

static std::string texts(const std::vector<Prediction> &ps) {
    std::string out;
    for (const auto &p : ps) {
        out += p.text + "/";
    }
    return out;
}

int main() {
    // the kana that are complete: a consonant of romaji still pending is not one
    check("pending k", completeKana(romajiToHiragana("osewanank")), "おせわなん");
    check("pending consonant", completeKana(romajiToHiragana("osewanak")), "おせわな");
    check("pending ky", completeKana(romajiToHiragana("osewanaky")), "おせわな");
    check("nothing pending", completeKana("おせわになって"), "おせわになって");
    check("n at the end is ん", completeKana(romajiToHiragana("osewan")), "おせわん");
    check("only a consonant", completeKana("k"), "");
    check("typed letters between kana stay", completeKana("おabcか"), "おabcか");
    check("empty", completeKana(""), "");

    // the head of the reading
    check("head of 4", headOf("けっきょくちらっと", 5), "けっきょく");
    check("head of 0", headOf("けっきょく", 0), "");

    const Prediction fromHead{"お世話になっております。", 0, "おせわになっております。"};
    const Prediction fromTail{"ちらっと見えるだけで使えない", 5, "ちらっとみえるだけでつかえない"};

    // the reading grows by one kana: what is still the next kana of the reading stays
    check("grows, head", texts(narrowedTo({fromHead}, "おせわに", "おせわにな")), "お世話になっております。/");
    check("grows, other kana", texts(narrowedTo({fromHead}, "おせわに", "おせわにた")), "");
    check("grows, tail", texts(narrowedTo({fromTail}, "けっきょくちらっとみ", "けっきょくちらっとみえ")),
          "ちらっと見えるだけで使えない/");
    check("grows, tail, other kana", texts(narrowedTo({fromTail}, "けっきょくちらっとみ", "けっきょくちらっとみお")), "");
    // a prediction must add at least two kana to what is typed
    check("grows to the end", texts(narrowedTo({fromHead}, "おせわになっておりま", "おせわになっております")), "");
    check("grows, two more", texts(narrowedTo({fromHead}, "おせわになっており", "おせわになっておりま")),
          "お世話になっております。/");
    // the same reading: all stay; a reading that is not a longer one: none
    check("same", texts(narrowedTo({fromHead, fromTail}, "あいうえお", "あいうえお")), "お世話になっております。/ちらっと見えるだけで使えない/");
    check("shorter", texts(narrowedTo({fromHead}, "おせわにな", "おせわに")), "");
    check("edited head", texts(narrowedTo({fromTail}, "けっきょくちらっと", "あっきょくちらっとみ")), "");
    // an answer without from and reading (a server that does not know tail=1): nothing is kept
    check("no reading", texts(narrowedTo({{"お世話に", 0, ""}}, "おせわ", "おせわに")), "");

    // the text committed
    check("commit from the head", committedText(fromHead, ""), "お世話になっております。");
    check("commit from the tail", committedText(fromTail, "結局"), "結局ちらっと見えるだけで使えない");
    check("listed, head converted", listedText(fromTail, "けっきょくちらっとみえる", "結局"),
          "結局ちらっと見えるだけで使えない");
    check("listed, head not yet", listedText(fromTail, "けっきょくちらっとみえる", ""),
          "けっきょくちらっと見えるだけで使えない");
    check("listed, from the head", listedText(fromHead, "おせわに", ""), "お世話になっております。");

    // the ghost: only what Tab can commit
    check("ghost, head", ghostText(fromHead, ""), "｜お世話になっております。");
    check("ghost, tail waiting", ghostText(fromTail, ""), "");
    check("ghost, tail", ghostText(fromTail, "結局"), "｜結局ちらっと見えるだけで使えない");

    if (failures == 0) {
        std::printf("prediction-tail-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
