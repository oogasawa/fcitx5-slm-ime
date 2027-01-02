// Tests of live conversion (src/main/cpp/live-conversion.h). No fcitx5 is needed.
#include "live-conversion.h"

#include <cstdio>
#include <string>
#include <vector>

using namespace llmime;

static int failures = 0;

static void check(const char *what, bool ok) {
    if (!ok) {
        std::printf("FAIL %s\n", what);
        failures++;
    }
}

int main() {
    // asked for at 20 characters, and again at each 20 more
    check("short", !wantsLiveConversion(19, 0, 20));
    check("at 20", wantsLiveConversion(20, 0, 20));
    check("once at 20", !wantsLiveConversion(21, 20, 20));
    check("not before 40", !wantsLiveConversion(39, 20, 20));
    check("at 40", wantsLiveConversion(40, 20, 20));
    check("count off", !wantsLiveConversion(100, 0, 0));
    // erased below the last one and typed again: asked for when it is 20 more than that
    check("after erasing", !wantsLiveConversion(25, 20, 20));
    // a punctuation mark typed: asked for at once, however short, but not for the mark alone nor twice
    check("comma", wantsLiveConversion(5, 0, 20, true));
    check("period after the one at 20", wantsLiveConversion(23, 20, 20, true));
    check("mark alone", !wantsLiveConversion(1, 0, 20, true));
    check("already asked", !wantsLiveConversion(5, 5, 20, true));
    // the count off (0, the default): a punctuation mark still asks for one
    check("count off, a mark", wantsLiveConversion(5, 0, 0, true));
    check("count off, a mark once", !wantsLiveConversion(5, 5, 0, true));
    check("count off, a mark alone", !wantsLiveConversion(1, 0, 0, true));
    check("ends with 、", endsWithPunctuation("きょうは、"));
    check("ends with 。", endsWithPunctuation("はれです。"));
    check("ends with ？", endsWithPunctuation("ですか？"));
    check("no mark", !endsWithPunctuation("きょうは"));
    check("mark inside", !endsWithPunctuation("きょうは、はれ"));
    check("empty", !endsWithPunctuation(""));
    check("a number may go on", mayBeInsideNumber("えんしゅうは3。") && mayBeInsideNumber("1、"));
    check("no number", !mayBeInsideNumber("はれです。") && !mayBeInsideNumber("。") && !mayBeInsideNumber("3"));
    // the user stopped typing: asked for unless one character, already asked or a letter pending
    check("paused", wantsPausedConversion("きょうは", ""));
    check("paused after a longer one", wantsPausedConversion("きょうはは", "きょうは"));
    check("paused, one character", !wantsPausedConversion("に", ""));
    check("paused, already asked", !wantsPausedConversion("きょうは", "きょうは"));
    check("paused, letter pending", !wantsPausedConversion("きょうはk", ""));
    check("paused, empty", !wantsPausedConversion("", ""));

    LiveConversion live{"いじょううったら", "以上打ったら"};
    check("shown with the kana after it", liveShown("いじょううったらいっかい", live) == "以上打ったらいっかい");
    check("shown alone", liveShown("いじょううったら", live) == "以上打ったら");
    check("erased into it", liveShown("いじょううった", live) == "いじょううった");
    check("changed inside it", liveShown("いじょうをうったら", live) == "いじょうをうったら");
    check("none", liveShown("いじょう", LiveConversion{}) == "いじょう");
    check("empty text", liveShown("いじょううったら", LiveConversion{"いじょううったら", ""}) == "いじょううったら");

    // the last bunsetsu is left as kana, unless the reading ends with a punctuation mark
    {
        const std::vector<LiveBunsetsu> answer{{"きょうは", "今日は"}, {"はれ", "晴れ"}};
        LiveConversion kept = liveConversionOf(answer, true);
        check("kept: reading", kept.reading == "きょうは");
        check("kept: text", kept.text == "今日は");
        check("kept: shown", liveShown("きょうはは", kept) == "今日はは");
        check("kept: the last stays kana", liveShown("きょうははれ", kept) == "今日ははれ");
        LiveConversion all = liveConversionOf(answer, false);
        check("all: reading", all.reading == "きょうははれ");
        check("all: text", all.text == "今日は晴れ");
        LiveConversion one = liveConversionOf({{"きょう", "今日"}}, true);
        check("one bunsetsu kept: no conversion", !liveConversionApplies("きょう", one));
        check("one bunsetsu kept: shown as kana", liveShown("きょう", one) == "きょう");
        check("no bunsetsu", !liveConversionApplies("", liveConversionOf({}, true)));
    }

    if (failures == 0) {
        std::printf("live-conversion-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
