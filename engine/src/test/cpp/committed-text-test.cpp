// Tests of the committed text the engine keeps (src/main/cpp/committed-text.h). No fcitx5 is needed.
#include "committed-text.h"

#include <cstdio>
#include <string>

using namespace llmime;

static int failures = 0;

static void check(const char *what, const std::string &got, const std::string &want) {
    if (got != want) {
        std::printf("FAIL %s: got \"%s\", want \"%s\"\n", what, got.c_str(), want.c_str());
        failures++;
    }
}

static void check(const char *what, bool got, bool want) {
    if (got != want) {
        std::printf("FAIL %s: got %d, want %d\n", what, got, want);
        failures++;
    }
}

int main() {
    // the last characters are counted in characters, so a character of three bytes is never cut
    check("shorter", lastChars("今日は", 5), "今日は");
    check("cut", lastChars("今日はいい天気", 4), "いい天気");
    check("mixed", lastChars("abc漢字", 3), "c漢字");
    check("zero", lastChars("漢字", 0), "");

    // the committed text keeps the last characters only
    check("append", appendCommitted("今日は", "いい天気です。", 5), "天気です。");
    check("append short", appendCommitted("", "猫", 500), "猫");

    // the last commit can be taken back only when the text ends with it
    check("ends", endsWithText("今日はいい天気", "いい天気"), true);
    check("not end", endsWithText("今日はいい天気", "今日は"), false);
    check("empty", endsWithText("今日は", ""), false);
    check("longer", endsWithText("天気", "いい天気"), false);

    check("without", withoutEnd("今日はいい天気", "いい天気"), "今日は");
    check("without other", withoutEnd("今日はいい天気", "猫"), "今日はいい天気");

    // a reading committed as it is (kana, nothing converted) is not kept as the text before the cursor
    check("reading as it is", committedAfterReading("今日は", "へんかんされてない", "へんかんされてない", 100), "今日は");
    check("reading as it is, empty", committedAfterReading("", "ひらがなだけ", "ひらがなだけ", 100), "");
    // a reading shown with a live conversion is the model's answer: kept
    check("live conversion kept", committedAfterReading("今日は", "変換されてない", "へんかんされてない", 100),
          "今日は変換されてない");
    // texts converted in the same field one after another stay, and a reading committed between them leaves no trace
    {
        std::string c = appendCommitted("", "今日は天気です。", 100);
        c = committedAfterReading(c, "ひらがな", "ひらがな", 100);
        c = appendCommitted(c, "明日は雨です。", 100);
        check("converted texts stay", c, "今日は天気です。明日は雨です。");
    }

    // the focus leaves the field: the committed text is forgotten
    check("focus out", committedAfterFocusOut("今日は天気です。"), "");
    // Enter with no reading: the committed text is forgotten
    check("bare enter", committedAfterBareEnter("今日は天気です。"), "");
    // texts converted one after another in the same field stay until one of these signs comes
    {
        std::string c = appendCommitted("", "今日は天気です。", 100);
        c = appendCommitted(c, "明日は雨です。", 100);
        check("same field stays", c, "今日は天気です。明日は雨です。");
        c = committedAfterBareEnter(c);
        c = appendCommitted(c, "次の文です。", 100);
        check("after the message was sent", c, "次の文です。");
    }

    if (failures == 0) {
        std::printf("committed-text-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
