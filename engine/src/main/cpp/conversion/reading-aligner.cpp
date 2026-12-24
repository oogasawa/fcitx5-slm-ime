#include "conversion/reading-aligner.h"

#include "conversion/text.h"

#include <cmath>
#include <optional>

namespace llmime::conversion {

namespace {

/**
 * The cost of a state that no alignment reaches. A quarter of the largest double, so that it is far above any real
 * cost and still leaves room to add to it.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kInfinity = std::numeric_limits<double>::max() / 4;
/**
 * The cost of a kana of the text that is not the character of the reading at its place (katakana and hiragana count
 * as the same). A larger value makes the alignment keep kana in place at the price of a longer or shorter run of
 * kanji; a smaller one lets it skip over a wrong kana.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kKanaMismatch = 4.0;
/**
 * The cost of a character that is neither kana nor kanji (ASCII, punctuation) that is not the character of the
 * reading at its place (full-width and half-width count as the same).
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kOtherMismatch = 1.0;
/**
 * The most characters of the reading that one kanji of a run may take. It bounds the search, so a run of kanji of
 * length n looks at lengths n to 5n.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kLongestPlausiblePerKanji = 5;
/**
 * The characters of the reading that one kanji is expected to take.
 *
 * A run of kanji costs {@code kSpreadCost} for every character its reading is longer or shorter than this times the
 * number of kanji. The value matters where no kana fixes the border of two bunsetsu, as between 機械 and 学習.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kPreferredPerKanji = 2.2;
/**
 * The cost of one character by which the reading of a run of kanji is longer or shorter than
 * {@code kPreferredPerKanji} for each kanji. A larger value ties each run of kanji more closely to the expected
 * length.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kSpreadCost = 0.3;
/**
 * The cost for each token above which {@code alignReadings} gives up the alignment and cuts the reading in
 * proportion to the segments. A larger value trusts the alignment more often; a smaller one falls back to the cut in
 * proportion sooner.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kGiveUpPerToken = 1.5;

/** The kind of a token, which decides how it is matched against the reading. */
enum class Kind {
    /** One hiragana or katakana character, which has to be at its place in the reading. */
    Kana,
    /** A run of kanji, which takes as many characters of the reading as are left between the kana around it. */
    Kanji,
    /** One other character (ASCII, punctuation), which is compared after the width is folded. */
    Other
};

/** A unit of the text that the alignment places in the reading. */
struct Token {
    /** How the token is matched. */
    Kind kind;
    /** The characters of the token: one for {@code Kana} and {@code Other}, the whole run for {@code Kanji}. */
    std::u32string text;
    /** The index of the segment the token comes from. */
    size_t segment;
};

/**
 * Cuts the segments into tokens: a run of kanji is one token, any other character is one token of its own. A token
 * never crosses a segment.
 *
 * @param segments the bunsetsu of the model's output; may be empty
 * @return the tokens of all segments in order
 */
std::vector<Token> tokenize(const std::vector<std::u32string> &segments) {
    std::vector<Token> tokens;
    for (size_t s = 0; s < segments.size(); s++) {
        const std::u32string &text = segments[s];
        size_t i = 0;
        while (i < text.size()) {
            if (isKanji(text[i])) {
                size_t j = i;
                while (j < text.size() && isKanji(text[j])) {
                    j++;
                }
                tokens.push_back({Kind::Kanji, text.substr(i, j - i), s});
                i = j;
            } else {
                tokens.push_back({isKana(text[i]) ? Kind::Kana : Kind::Other, text.substr(i, 1), s});
                i++;
            }
        }
    }
    return tokens;
}

/** The cheapest way to place the tokens in the reading. */
struct Alignment {
    /** Where every token ends in the reading: an index in {@code [0, reading.size()]}, not decreasing. */
    std::vector<size_t> ends;
    /** The total cost of the alignment. */
    double cost;
};

/**
 * Finds the cheapest alignment of the tokens with the whole reading by dynamic programming. Every token takes
 * consecutive characters, and the last token ends at the end of the reading.
 *
 * A kana or other token takes one character at the cost of its mismatch (kKanaMismatch, kOtherMismatch). A kanji
 * token takes from one to {@code kLongestPlausiblePerKanji} characters for each of its kanji, at the cost of its
 * difference from {@code kPreferredPerKanji} for each kanji. The time and the memory grow with the number of tokens
 * times the length of the reading, the time also with the longest run of kanji.
 *
 * @param reading the hiragana the user typed; may be empty
 * @param tokens the tokens of the text, in order; may be empty
 * @return the alignment, or no value when the tokens cannot cover the reading exactly (an empty {@code tokens}
 *         covers only an empty reading)
 */
std::optional<Alignment> cheapest(const std::u32string &reading, const std::vector<Token> &tokens) {
    size_t m = reading.size();
    size_t n = tokens.size();
    std::vector<std::vector<double>> cost(n + 1, std::vector<double>(m + 1, kInfinity));
    std::vector<std::vector<size_t>> from(n + 1, std::vector<size_t>(m + 1, 0));
    cost[0][0] = 0;
    for (size_t t = 0; t < n; t++) {
        const Token &token = tokens[t];
        for (size_t i = 0; i <= m; i++) {
            double here = cost[t][i];
            if (here >= kInfinity) {
                continue;
            }
            if (token.kind == Kind::Kanji) {
                size_t len = token.text.size();
                size_t longest = static_cast<size_t>(
                    std::min(static_cast<double>(m - i), kLongestPlausiblePerKanji * static_cast<double>(len)));
                for (size_t k = len; k <= longest; k++) {
                    double c = here + kSpreadCost * std::fabs(static_cast<double>(k) - kPreferredPerKanji * len);
                    if (c < cost[t + 1][i + k]) {
                        cost[t + 1][i + k] = c;
                        from[t + 1][i + k] = i;
                    }
                }
            } else if (i < m) {
                double step;
                if (token.kind == Kind::Kana) {
                    step = toHiragana(token.text[0]) == toHiragana(reading[i]) ? 0 : kKanaMismatch;
                } else {
                    step = foldWidth(token.text[0]) == foldWidth(reading[i]) ? 0 : kOtherMismatch;
                }
                if (here + step < cost[t + 1][i + 1]) {
                    cost[t + 1][i + 1] = here + step;
                    from[t + 1][i + 1] = i;
                }
            }
        }
    }
    if (cost[n][m] >= kInfinity) {
        return std::nullopt;
    }
    Alignment alignment{std::vector<size_t>(n), cost[n][m]};
    size_t i = m;
    for (size_t t = n; t >= 1; t--) {
        alignment.ends[t - 1] = i;
        i = from[t][i];
    }
    return alignment;
}

/**
 * Cuts the reading in proportion to the lengths of the segments, the fall-back when no alignment is cheap enough.
 * An empty segment counts as one character. The border after each segment but the last is the rounded share of the
 * reading, never before the end of the previous piece.
 *
 * @param reading the hiragana the user typed; may be empty
 * @param segments the bunsetsu of the model's output; may be empty
 * @return one piece per segment; the pieces joined give {@code reading} back
 */
std::vector<std::u32string> proportional(const std::u32string &reading, const std::vector<std::u32string> &segments) {
    size_t total = 0;
    for (const auto &s : segments) {
        total += std::max<size_t>(1, s.size());
    }
    std::vector<std::u32string> result;
    size_t taken = 0;
    size_t cumulative = 0;
    for (size_t s = 0; s < segments.size(); s++) {
        cumulative += std::max<size_t>(1, segments[s].size());
        long end = s == segments.size() - 1
                       ? static_cast<long>(reading.size())
                       : std::lround(static_cast<double>(reading.size()) * cumulative / total);
        end = std::max<long>(static_cast<long>(taken), std::min<long>(static_cast<long>(reading.size()), end));
        result.push_back(reading.substr(taken, static_cast<size_t>(end) - taken));
        taken = static_cast<size_t>(end);
    }
    return result;
}
} // namespace

double alignmentCost(const std::u32string &reading, const std::u32string &text) {
    auto alignment = cheapest(reading, tokenize({text}));
    return alignment ? alignment->cost : std::numeric_limits<double>::infinity();
}

std::vector<std::u32string> alignReadings(const std::u32string &reading, const std::vector<std::u32string> &segments) {
    if (segments.empty()) {
        return {};
    }
    if (segments.size() == 1) {
        return {reading};
    }
    std::vector<Token> tokens = tokenize(segments);
    auto alignment = cheapest(reading, tokens);
    if (!alignment || alignment->cost > kGiveUpPerToken * static_cast<double>(tokens.size())) {
        return proportional(reading, segments);
    }
    std::vector<std::u32string> result;
    size_t segmentStart = 0;
    size_t tokenIndex = 0;
    for (size_t s = 0; s < segments.size(); s++) {
        size_t last = tokenIndex;
        while (last < tokens.size() && tokens[last].segment == s) {
            last++;
        }
        size_t end = last > tokenIndex ? alignment->ends[last - 1] : segmentStart;
        result.push_back(reading.substr(segmentStart, end - segmentStart));
        segmentStart = end;
        tokenIndex = last;
    }
    return result;
}
} // namespace llmime::conversion
