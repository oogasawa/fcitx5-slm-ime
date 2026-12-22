#pragma once
// Live conversion: once the reading grows long, the engine has it converted on another thread and shows the
// conversion in place of the reading, so that a long sentence is not a long run of kana until the user presses the
// convert key. Kept apart from the engine so that it can be tested without fcitx5
// (src/test/cpp/live-conversion-test.cpp).
#include "romaji.h"

#include <cstddef>
#include <string>
#include <vector>

namespace llmime {

// A conversion of the start of the reading: the reading it was made from and the text the server gave for it.
struct LiveConversion {
    std::string reading;

    std::string text;
};

// Whether `reading` ends with a mark that closes a phrase or a sentence (、。，．！？): the user has finished a part of
// it, which is then worth converting however short it is.
inline bool endsWithPunctuation(const std::string &reading) {
    static const char *const marks[] = {"、", "。", "，", "．", "！", "？"};
    for (const char *mark : marks) {
        const std::string m(mark);
        if (reading.size() >= m.size() && reading.compare(reading.size() - m.size(), m.size(), m) == 0) {
            return true;
        }
    }
    return false;
}

// Whether a reading of `chars` characters is to be converted now, the last conversion having been asked for at
// `askedAt` characters (0 when none): whenever it has grown to end with a punctuation mark (`punctuated`) and holds
// something before it, and, when `every` is not 0, at `every` characters and at each `every` more. The model takes
// a conversion at a time, so a conversion asked for every few characters keeps it busy while the user types and
// makes the convert key wait: by default (`every` 0) only the punctuation marks and the pause ask for one.
inline bool wantsLiveConversion(size_t chars, size_t askedAt, size_t every, bool punctuated = false) {
    if (chars <= askedAt) {
        return false;
    }
    return (punctuated && chars >= 2) || (every != 0 && chars >= every && chars >= askedAt + every);
}

// Whether `reading`, the user having stopped typing, is to be converted now, `askedFor` being the reading last asked
// for: when it has two characters or more (one alone is often a particle, に or を, better left as kana), is not the
// one already asked for, and does not end with a letter still waiting for the rest of its kana (the k of か).
inline bool wantsPausedConversion(const std::string &reading, const std::string &askedFor) {
    if (reading.empty() || reading == askedFor || static_cast<unsigned char>(reading.back()) < 0x80) {
        return false;
    }
    return utf8CharCount(reading) >= 2;
}

// One bunsetsu of the answer of the server: its reading and the text the model gives for it.
struct LiveBunsetsu {
    std::string reading;

    std::string text;
};

// Whether the conversion is still one of the start of `reading`: the user may have erased into it since.
inline bool liveConversionApplies(const std::string &reading, const LiveConversion &live) {
    return !live.reading.empty() && !live.text.empty() && reading.size() >= live.reading.size() &&
           reading.compare(0, live.reading.size(), live.reading) == 0;
}

// The conversion to show for the bunsetsu of an answer. The last bunsetsu is left out, so that it stays kana: the next
// key the user types can change where it ends and what it is, and a conversion that changes under the user's eyes at
// each key is worse than the kana. `keepLast` is false when the reading ends with a punctuation mark: the user has
// finished the phrase and the last bunsetsu is converted too. An answer of one bunsetsu, kept, has nothing to show:
// the conversion is empty then, and liveConversionApplies() is false for it.
inline LiveConversion liveConversionOf(const std::vector<LiveBunsetsu> &bunsetsu, bool keepLast) {
    LiveConversion live;
    size_t count = bunsetsu.size();
    if (keepLast && count > 0) {
        count--;
    }
    for (size_t i = 0; i < count; i++) {
        live.reading += bunsetsu[i].reading;
        live.text += bunsetsu[i].text;
    }
    return live;
}

// What is shown for `reading`: the conversion of its start, then the kana typed after it; the reading itself when
// there is no conversion of its start.
inline std::string liveShown(const std::string &reading, const LiveConversion &live) {
    if (!liveConversionApplies(reading, live)) {
        return reading;
    }
    return live.text + reading.substr(live.reading.size());
}
} // namespace llmime
