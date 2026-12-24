#include "conversion/hint-substitution.h"

#include "conversion/reading-aligner.h"

#include <algorithm>

namespace llmime::conversion {

namespace {

/**
 * The words a bunsetsu may begin with before a word of the dictionary: right, left and both sides, which the medical
 * text puts in front of the names of parts of the body (うかようむきはい, 右下葉無気肺, which the dictionary has as
 * 下葉無気肺). A short list, so that a hint is not taken where a kana of another word comes before it. Each entry
 * holds the reading and the word of the prefix.
 */
const std::vector<Hint> kPrefixes = {{U"う", U"右"}, {U"さ", U"左"}, {U"りょう", U"両"}};

/**
 * Tells whether a character is a hiragana (with the iteration mark and ー); katakana is not counted as kana here.
 *
 * @param c a code point
 * @return true for U+3041 to U+309F and ー
 */
bool isKana(char32_t c) { return (c >= 0x3041 && c <= 0x309F) || c == U'ー'; }

/**
 * Replaces bunsetsu {@code i} and those after it that the hint covers, if the rules of the file comment of
 * hint-substitution.h let it. Nothing changes when a rule fails or the bunsetsu from {@code i} to the end of the
 * output do not reach the end of the hint's reading.
 *
 * @param reading the hiragana the user typed
 * @param texts the texts of the bunsetsu; on success the bunsetsu from {@code i} to the one that holds the end of the
 *        hint's reading are merged into {@code texts[i]}, which becomes the word of the hint followed by what was left
 *        of their text
 * @param readings the readings of the bunsetsu, one for each of {@code texts}; changed together with {@code texts}
 * @param i the index of the first bunsetsu the hint may replace
 * @param start the index in {@code reading} where bunsetsu {@code i} starts
 * @param hint the hint to put in; its reading starts at {@code start} in {@code reading}
 * @param hints the words of the dictionary for the hint's reading, to know whether the model wrote one of them
 */
void replace(const std::u32string &reading, std::vector<std::u32string> &texts, std::vector<std::u32string> &readings,
             size_t i, size_t start, const Hint &hint, const std::vector<Hint> &hints) {
    size_t end = start + hint.reading.size();
    size_t at = start;
    for (size_t j = i; j < texts.size(); j++) {
        at += readings[j].size();
        if (at < end) {
            continue;
        }
        std::u32string tail = reading.substr(end, at - end);
        std::u32string joined;
        for (size_t k = i; k <= j; k++) {
            joined += texts[k];
        }
        const std::u32string &word = hint.word;
        if (joined.size() < word.size()) {
            return;
        }
        std::u32string part = joined.substr(0, word.size());
        std::u32string rest = joined.substr(word.size());
        bool follows = rest.empty() ? tail.empty() : isKana(rest[0]) && !tail.empty() && tail[0] == rest[0];
        bool written = std::any_of(hints.begin(), hints.end(),
                                   [&](const Hint &h) { return h.reading == hint.reading && h.word == part; });
        bool keepsItsKana = isKana(part[0]) && word[0] != part[0];
        if (!follows || written || part.empty() || isKana(part.back()) || keepsItsKana) {
            return;
        }
        texts.erase(texts.begin() + static_cast<long>(i) + 1, texts.begin() + static_cast<long>(j) + 1);
        readings.erase(readings.begin() + static_cast<long>(i) + 1, readings.begin() + static_cast<long>(j) + 1);
        texts[i] = word + rest;
        readings[i] = reading.substr(start, at - start);
        return;
    }
}

/**
 * Cuts the output of the model at its '|' signs.
 *
 * @param output the model's output, with '|' between the bunsetsu
 * @return the bunsetsu; at least one element, which is empty for an empty output
 */
std::vector<std::u32string> split(const std::u32string &output) {
    std::vector<std::u32string> parts(1);
    for (char32_t c : output) {
        if (c == U'|') {
            parts.emplace_back();
        } else {
            parts.back().push_back(c);
        }
    }
    return parts;
}

/**
 * Tells whether a text holds a prefix at an index.
 *
 * @param text the text to look in
 * @param prefix the characters to look for
 * @param at the index in {@code text} where {@code prefix} should start; defaults to the start
 * @return true when {@code prefix} fits in {@code text} from {@code at} and is equal there
 */
bool startsWith(const std::u32string &text, const std::u32string &prefix, size_t at = 0) {
    return text.size() >= at + prefix.size() && text.compare(at, prefix.size(), prefix) == 0;
}
} // namespace

std::u32string substituteHints(const std::u32string &reading, const std::u32string &output,
                               const std::vector<Hint> &hints) {
    if (hints.empty()) {
        return output;
    }
    std::vector<std::u32string> texts = split(output);
    std::u32string plain;
    for (const auto &t : texts) {
        plain += t;
    }
    if (plain.empty()) {
        return output;
    }
    std::vector<std::u32string> readings = alignReadings(reading, texts);
    for (const Hint &hint : hints) {
        size_t start = 0;
        for (size_t i = 0; i < texts.size(); i++) {
            if (startsWith(reading, hint.reading, start)) {
                replace(reading, texts, readings, i, start, hint, hints);
            } else {
                for (const Hint &prefix : kPrefixes) {
                    if (startsWith(reading, prefix.reading, start) &&
                        startsWith(reading, hint.reading, start + prefix.reading.size())) {
                        std::vector<Hint> withPrefix;
                        for (const Hint &h : hints) {
                            withPrefix.push_back({prefix.reading + h.reading, prefix.word + h.word});
                        }
                        replace(reading, texts, readings, i, start,
                                {prefix.reading + hint.reading, prefix.word + hint.word}, withPrefix);
                    }
                }
            }
            start += readings[i].size();
        }
    }
    std::u32string result;
    for (size_t i = 0; i < texts.size(); i++) {
        result += (i ? U"|" : U"") + texts[i];
    }
    return result;
}
} // namespace llmime::conversion
