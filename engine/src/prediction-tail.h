// The logic of the predictions shown under the reading that needs no fcitx5: the kana of the reading that are
// complete (without a romaji consonant still pending), the predictions that stay right when the reading grows by one
// kana, and the text a prediction commits. The server finds a prediction from the head of the reading typed or from
// the tail of it ({@code from} kana in); a prediction from the tail is committed after the conversion of the head.
#pragma once

#include "romaji.h"

#include <string>
#include <vector>

namespace llmime {

// A prediction of the server: the text, the kana of the reading typed before the part it was found by (from), and the
// reading the server kept for it
struct Prediction {
    std::string text;
    int from = 0;
    std::string reading;
};

// The fewest kana of the reading typed that the server matches from a position (Predictions.MIN_TAIL)
constexpr int kMinTail = 4;
// The kana a prediction adds to the part of the reading it was found by, at least (Predictions.FEWEST_MORE)
constexpr int kFewestMore = 2;

// What the reading shows without the letters of a romaji consonant that is pending at its end ("おせわなk" gives
// "おせわな"): only those are not kana yet, and a prediction is looked for by the kana
inline std::string completeKana(const std::string &shown) {
    size_t end = shown.size();
    while (end > 0) {
        unsigned char c = static_cast<unsigned char>(shown[end - 1]);
        if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
            end--;
        } else {
            break;
        }
    }
    return shown.substr(0, end);
}

inline bool startsWith(const std::string &s, const std::string &prefix) {
    return s.size() >= prefix.size() && s.compare(0, prefix.size(), prefix) == 0;
}

// The first `from` kana of the reading: what is converted before the text of a prediction found from the tail
inline std::string headOf(const std::string &typed, int from) {
    return utf8Substr(typed, 0, static_cast<size_t>(from < 0 ? 0 : from));
}

// The predictions found for the reading `was` that are right for `now` too, which is `was` with kana after it: the
// kana typed since are the next kana of the reading the server kept for the prediction, and the prediction still adds
// at least kFewestMore kana. For any other `now` none are, but `now` equal to `was`, for which all are.
inline std::vector<Prediction> narrowedTo(const std::vector<Prediction> &found, const std::string &was,
                                          const std::string &now) {
    if (now == was) {
        return found;
    }
    std::vector<Prediction> kept;
    if (!startsWith(now, was)) {
        return kept;
    }
    const size_t typedKana = utf8CharCount(now);
    for (const Prediction &p : found) {
        if (p.from < 0 || static_cast<size_t>(p.from) + kMinTail > typedKana) {
            continue;
        }
        const size_t tailKana = typedKana - static_cast<size_t>(p.from);
        if (utf8CharCount(p.reading) < tailKana + kFewestMore) {
            continue;
        }
        if (utf8Substr(p.reading, 0, tailKana) == utf8Substr(now, static_cast<size_t>(p.from), tailKana)) {
            kept.push_back(p);
        }
    }
    return kept;
}

// Whether a prediction is committed after the conversion of the head of the reading
inline bool needsHead(const Prediction &p) { return p.from > 0; }

// The text a prediction commits: its text, after the head of the reading as converted for a prediction from the tail
inline std::string committedText(const Prediction &p, const std::string &headConverted) {
    return needsHead(p) ? headConverted + p.text : p.text;
}

// The text of the prediction in the list: as it is committed when the head is converted (headConverted not empty),
// else after the head as it is typed
inline std::string listedText(const Prediction &p, const std::string &typed, const std::string &headConverted) {
    if (!needsHead(p)) {
        return p.text;
    }
    return (headConverted.empty() ? headOf(typed, p.from) : headConverted) + p.text;
}

// The text after the reading, in the preedit, that shows what Tab commits: a mark that divides it from the reading
// and the text committed. Empty when the prediction cannot be committed yet (its head is not converted).
inline std::string ghostText(const Prediction &p, const std::string &headConverted) {
    if (needsHead(p) && headConverted.empty()) {
        return "";
    }
    return "｜" + committedText(p, headConverted);
}

} // namespace llmime
