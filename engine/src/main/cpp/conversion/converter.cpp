#include "conversion/converter.h"

#include "conversion/hint-substitution.h"
#include "conversion/reading-aligner.h"
#include "conversion/text.h"

#include <algorithm>
#include <cmath>
#include <numeric>

namespace llmime::conversion {

namespace {

/**
 * The user can pick among at least this many candidates for a bunsetsu, whatever the engine asked for. A request for
 * fewer is raised to this; a larger value asks the dictionary for more candidates in every bunsetsu.
 * Chosen by hand; no measurement is recorded.
 */
constexpr size_t kAtLeastCandidates = 50;
/**
 * The model's answer is checked against the reading only if it cannot be explained better than this: an alignment
 * cost below this value leaves the answer as it is. A smaller value puts characters back more often.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kUnexplainedCost = 3.0;
/**
 * A reading explains the answer well if it costs no more than this. A larger value accepts a worse match when the
 * last characters of the reading are put back.
 * Chosen by hand; no measurement is recorded.
 */
constexpr double kExplainedCost = 1.0;
/**
 * The most characters of the end of a reading that are put back. A larger value lets {@code covered} restore a
 * longer left-out ending.
 * Chosen by hand; no measurement is recorded.
 */
constexpr size_t kMostPutBack = 3;
/**
 * The longest reading the model converts in one run, in characters. The source (the context, SEP, the reading, EOS)
 * and the answer (the text with '|' between the bunsetsu) must both fit in max_len positions; a longer reading is
 * converted in pieces of at most this many characters. A larger value risks a source or answer that does not fit the
 * positions of the model; a smaller one makes more pieces.
 * The value 64 itself: Chosen by hand; no measurement is recorded.
 */
constexpr size_t kLongestPiece = 64;
/**
 * A piece is cut after a punctuation mark when there is one in the last characters it may take: the last this many
 * characters of the longest piece, in characters. A larger value cuts at punctuation more often and makes shorter
 * pieces.
 * Chosen by hand; no measurement is recorded.
 */
constexpr size_t kLookBackForPunctuation = 32;

/**
 * Concatenates the parts, one after the other.
 *
 * @param parts the strings; may be empty
 * @return all of them joined; empty when {@code parts} is empty
 */
std::u32string joined(const std::vector<std::u32string> &parts) {
    std::u32string all;
    for (const auto &p : parts) {
        all += p;
    }
    return all;
}

/** A stretch of digits in a text. */
struct DigitRun {
    /** The index of its first digit in the text. */
    size_t start;
    /** The index after its last digit. */
    size_t end;
    /** The digits as ASCII, without the '|' between them. */
    std::u32string digits;
};

/**
 * Finds the runs of digits in a text. Full-width digits count as digits, and a '|' between two digits does not end a
 * run: the model may put the border of a bunsetsu inside a long number.
 *
 * @param text the text; may be empty
 * @return the runs in the order of the text
 */
std::vector<DigitRun> digitRuns(const std::u32string &text) {
    std::vector<DigitRun> runs;
    bool open = false; // only '|' signs, or nothing, since the last digit
    for (size_t i = 0; i < text.size(); i++) {
        char32_t c = foldWidth(text[i]);
        if (c >= U'0' && c <= U'9') {
            if (!open) {
                runs.push_back({i, i, U""});
                open = true;
            }
            runs.back().end = i + 1;
            runs.back().digits.push_back(c);
        } else if (c != U'|') {
            open = false;
        }
    }
    return runs;
}

/**
 * Drops the repetitions of a character that follow it directly: 10000 becomes 10, 1223 becomes 123.
 *
 * @param text the text; may be empty
 * @return the text with every repeated character once
 */
std::u32string withoutRepeats(std::u32string text) {
    text.erase(std::unique(text.begin(), text.end()), text.end());
    return text;
}

/**
 * Finds where the piece of a long reading that starts at {@code start} ends: after the last punctuation mark within
 * reach, else at the longest piece. The last piece of the reading ends at its end.
 *
 * @param reading the typed hiragana
 * @param start the index where the piece starts; less than {@code reading.size()}
 * @return the index after the last character of the piece, above {@code start} and at most
 *         {@code start + kLongestPiece}
 */
size_t pieceEnd(const std::u32string &reading, size_t start) {
    size_t end = std::min(reading.size(), start + kLongestPiece);
    if (end == reading.size()) {
        return end;
    }
    static const std::u32string marks = U"、。，．！？!?・」』）";
    for (size_t at = end; at > start + kLongestPiece - kLookBackForPunctuation; at--) {
        if (marks.find(reading[at - 1]) != std::u32string::npos) {
            return at;
        }
    }
    return end;
}

/**
 * Makes a JSON array of UTF-8 strings from strings.
 *
 * @param values the strings; may be empty
 * @return the array, in the same order
 */
nlohmann::json strings(const std::vector<std::u32string> &values) {
    nlohmann::json array = nlohmann::json::array();
    for (const auto &v : values) {
        array.push_back(toU8(v));
    }
    return array;
}

/**
 * Reads a string member of a request.
 *
 * @param object the JSON object of the request
 * @param name the name of the member
 * @return the member as UTF-32; empty when there is no such member or it is not a string
 */
std::u32string text(const nlohmann::json &object, const char *name) {
    auto it = object.find(name);
    return it != object.end() && it->is_string() ? toU32(it->get<std::string>()) : std::u32string();
}

/**
 * Tells whether every character of a text is Japanese: kana, kanji, the Japanese punctuation and half-width
 * katakana.
 *
 * @param text the text; an empty text counts as Japanese
 * @return true when every character is hiragana or katakana (U+3040 to U+30FF, small katakana extensions U+31F0 to
 *         U+31FF), half-width katakana (U+FF66 to U+FF9D), a kanji, 〇, or one of ー々、。！？「」『』（）…・
 */
bool onlyJapanese(const std::u32string &text) {
    static const std::u32string extra = U"ー々、。！？「」『』（）…・";
    for (char32_t c : text) {
        bool japanese = (c >= 0x3040 && c <= 0x309F) || (c >= 0x30A0 && c <= 0x30FF) ||
                        (c >= 0x31F0 && c <= 0x31FF) || (c >= 0xFF66 && c <= 0xFF9D) || isKanji(c) ||
                        c == U'〇' || extra.find(c) != std::u32string::npos;
        if (!japanese) {
            return false;
        }
    }
    return true;
}

/**
 * Reads how many candidates a request asks for ("n"): at least {@code kAtLeastCandidates}.
 *
 * @param request the JSON object of the request
 * @return the value of "n" when it is an integer above 0 and above {@code kAtLeastCandidates}; otherwise
 *         {@code kAtLeastCandidates}
 */
size_t wanted(const nlohmann::json &request) {
    auto it = request.find("n");
    size_t asked = it != request.end() && it->is_number_integer() && it->get<long>() > 0
                       ? static_cast<size_t>(it->get<long>())
                       : 0;
    return std::max(asked, kAtLeastCandidates);
}
} // namespace

Converter::Converter(const ConverterSettings &settings, std::unique_ptr<CandidateSource> source)
    : hints_(settings.hintsPath, settings.mostHints),
      model_(settings.weightsPath),
      settings_(settings),
      source_(std::move(source)),
      tokenizer_(settings.tokenizerPath) {
    barId_ = tokenizer_.idOf(U'|');
}

std::u32string covered(const std::u32string &reading, const std::u32string &answer) {
    if (answer.empty() || reading.size() < 2) {
        return answer;
    }
    std::u32string plain;
    for (char32_t c : answer) {
        if (c != U'|') {
            plain.push_back(c);
        }
    }
    if (plain.empty() || !onlyJapanese(plain) || alignmentCost(reading, plain) < kUnexplainedCost) {
        return answer;
    }
    for (size_t k = 1; k <= kMostPutBack && k < reading.size(); k++) {
        if (alignmentCost(reading.substr(0, reading.size() - k), plain) <= kExplainedCost) {
            return answer + reading.substr(reading.size() - k);
        }
    }
    return answer;
}

std::u32string typedDigits(const std::u32string &reading, const std::u32string &answer) {
    std::vector<DigitRun> typed = digitRuns(reading);
    std::vector<DigitRun> written = digitRuns(answer);
    if (typed.size() != written.size()) {
        return answer;
    }
    std::u32string result;
    size_t copied = 0; // the characters of the answer that are in the result, or replaced in it
    for (size_t i = 0; i < typed.size(); i++) {
        if (typed[i].digits != written[i].digits &&
            withoutRepeats(typed[i].digits) == withoutRepeats(written[i].digits)) {
            result += answer.substr(copied, written[i].start - copied);
            result += reading.substr(typed[i].start, typed[i].end - typed[i].start);
            copied = written[i].end;
        }
    }
    return result + answer.substr(copied);
}

std::vector<ReadText> readTexts(const std::u32string &reading, const std::vector<std::u32string> &texts) {
    std::vector<std::u32string> readings = alignReadings(reading, texts);
    std::vector<ReadText> result;
    std::u32string unread; // the texts at the start that have no reading
    for (size_t i = 0; i < texts.size(); i++) {
        if (!readings[i].empty()) {
            result.push_back({readings[i], unread + texts[i]});
            unread.clear();
        } else if (!result.empty()) {
            result.back().text += texts[i];
        } else {
            unread += texts[i];
        }
    }
    return result;
}

std::u32string translateKeepingBars(
    const std::u32string &input, const std::u32string &context,
    const std::function<std::u32string(const std::u32string &, const std::u32string &)> &translate) {
    std::u32string answer;
    std::u32string before = context;
    for (size_t start = 0;;) {
        size_t bar = input.find(U'|', start);
        std::u32string piece = input.substr(start, bar == std::u32string::npos ? std::u32string::npos : bar - start);
        if (!piece.empty()) {
            std::u32string converted = covered(piece, translate(piece, before));
            answer += (answer.empty() ? U"" : U"|") + converted;
            for (char32_t c : converted) {
                if (c != U'|') {
                    before.push_back(c);
                }
            }
        }
        if (bar == std::u32string::npos) {
            return answer;
        }
        answer += answer.empty() ? U"\x1e" : U"|\x1e";
        before.push_back(U'|');
        start = bar + 1;
    }
}

std::vector<std::u32string> modelSegments(const std::u32string &input, const std::u32string &translated) {
    std::u32string answer = covered(input, translated);
    std::vector<std::u32string> segments;
    size_t start = 0;
    while (start <= answer.size()) {
        size_t bar = answer.find(U'|', start);
        size_t end = bar == std::u32string::npos ? answer.size() : bar;
        if (end > start) {
            std::u32string segment = answer.substr(start, end - start);
            // A sign the user typed (translateKeepingBars)
            std::replace(segment.begin(), segment.end(), U'\x1e', U'|');
            segments.push_back(std::move(segment));
        }
        if (bar == std::u32string::npos) {
            break;
        }
        start = bar + 1;
    }
    if (segments.empty()) {
        segments.push_back(input);
    }
    return segments;
}

std::vector<int> Converter::sourceIds(const std::u32string &input, const std::u32string &context,
                                      std::vector<Hint> *hints) const {
    // As many characters before the cursor as the model was trained to read (in the header of its weights), and no
    // more characters in all than the longest source it was trained with (its positions are that many and 4 more).
    const size_t contextChars = static_cast<size_t>(model_.config().contextChars);
    const size_t longest = static_cast<size_t>(std::max(model_.config().maxLen - 4, 1));
    std::vector<Hint> found = hints_.of(input);
    std::vector<int> ids;
    for (char32_t c : hintedSource(context, input, contextChars, found, longest)) {
        ids.push_back(c == U'\x1f' ? Tokenizer::kSep : tokenizer_.idOf(c));
    }
    ids.push_back(model::Transformer::kEos);
    if (hints != nullptr) {
        *hints = hintsRead(input, std::move(found), longest);
    }
    return ids;
}

std::u32string Converter::translate(const std::u32string &input, const std::u32string &context) const {
    if (input.find(U'|') != std::u32string::npos) {
        return translateKeepingBars(input, context, [this](const std::u32string &piece, const std::u32string &before) {
            return translate(piece, before);
        });
    }
    if (input.size() <= kLongestPiece) {
        return run(input, context);
    }
    // A long reading in pieces, each after the text before it and the conversion of the pieces before it
    std::u32string answer;
    std::u32string before = context;
    for (size_t start = 0; start < input.size();) {
        size_t end = pieceEnd(input, start);
        std::u32string piece = input.substr(start, end - start);
        std::u32string converted = covered(piece, run(piece, before));
        if (!answer.empty() && !converted.empty()) {
            answer.push_back(U'|');
        }
        answer += converted;
        for (char32_t c : converted) {
            if (c != U'|') {
                before.push_back(c);
            }
        }
        start = end;
    }
    return answer;
}

std::u32string Converter::translate(const model::Transformer::Memory &memory, const std::u32string &input) const {
    int readingLen = static_cast<int>(input.size()) + 1;
    return tokenizer_.decode(model_.greedy(memory, readingLen, barId_));
}

std::u32string Converter::convert(const std::u32string &input, const std::u32string &context) {
    return joined(modelSegments(input, translate(input, context)));
}

std::u32string Converter::run(const std::u32string &input, const std::u32string &context,
                              std::shared_ptr<const model::Transformer::Memory> *memory) const {
    std::vector<Hint> hints;
    std::vector<int> ids = sourceIds(input, context, &hints);
    std::shared_ptr<const model::Transformer::Memory> encoded;
    if (memory != nullptr) {
        encoded = model_.encode(ids);
        *memory = encoded;
    }
    std::u32string decoded = recent_.answer(ids, static_cast<int>(input.size()), [&] {
        if (!encoded) {
            encoded = model_.encode(ids);
        }
        return translate(*encoded, input);
    });
    // The model may lose count of a digit typed many times in a row. The words it could not copy from its hints are
    // put in by rule.
    return substituteHints(input, typedDigits(input, decoded), hints);
}

std::vector<std::u32string> Converter::withAlternatives(const std::u32string &own, const std::u32string &reading,
                                                        const model::Transformer::Memory *memory, size_t wanted) {
    std::vector<std::u32string> first = {own};
    std::vector<std::u32string> others;
    if (source_) {
        for (auto &candidate : source_->candidates(reading, wanted)) {
            if (std::find(first.begin(), first.end(), candidate) == first.end() &&
                std::find(others.begin(), others.end(), candidate) == others.end()) {
                others.push_back(std::move(candidate));
            }
        }
    }
    std::vector<std::u32string> all = first;
    if (others.empty() || memory == nullptr) {
        all.insert(all.end(), others.begin(), others.end());
        return all;
    }
    // The model scores the first candidates of the dictionary after the text before the bunsetsu; the others stay
    // after them in the order of the dictionary.
    size_t count = std::min(others.size(), settings_.mostScored);
    std::vector<std::vector<int>> texts;
    for (size_t i = 0; i < count; i++) {
        texts.push_back(tokenizer_.encode(others[i]));
    }
    std::vector<double> scores = model_.logProbabilities(*memory, texts);
    scores.resize(others.size(), -INFINITY);
    std::vector<size_t> order(others.size());
    std::iota(order.begin(), order.end(), 0);
    std::stable_sort(order.begin(), order.end(), [&](size_t a, size_t b) {
        return scores[a] - settings_.sourceWeight * std::log1p(static_cast<double>(a)) >
               scores[b] - settings_.sourceWeight * std::log1p(static_cast<double>(b));
    });
    for (size_t i : order) {
        all.push_back(others[i]);
    }
    return all;
}

std::vector<std::u32string> Converter::segmentCandidates(const std::u32string &input, const std::u32string &context,
                                                         size_t wanted, std::u32string *output) {
    // One run of the encoder for the conversion and for the scores of the dictionary candidates. A reading too long
    // for one run is converted in pieces, and its dictionary candidates are left in the order of the dictionary.
    std::shared_ptr<const model::Transformer::Memory> memory;
    std::u32string translated;
    // A reading with a typed "|" is converted in the stretches between the signs, without one encoding of the whole
    if (input.size() <= kLongestPiece && input.find(U'|') == std::u32string::npos) {
        translated = run(input, context, &memory);
    } else {
        translated = translate(input, context);
    }
    std::u32string own = joined(modelSegments(input, translated));
    if (output != nullptr) {
        *output = own;
    }
    return withAlternatives(own, input, memory.get(), wanted);
}

std::vector<Converter::Segment> Converter::segmentConvert(const std::u32string &input, const std::u32string &context,
                                                          size_t wanted) {
    std::vector<std::u32string> texts = modelSegments(input, translate(input, context));
    std::vector<Segment> segments;
    for (const ReadText &part : readTexts(input, texts)) {
        segments.push_back({part.reading, withAlternatives(part.text, part.reading, nullptr, wanted)});
    }
    return segments;
}

nlohmann::json Converter::post(const std::string &path, const nlohmann::json &request) {
    if (path == "/api/segment-convert") {
        nlohmann::json segments = nlohmann::json::array();
        for (const auto &s : segmentConvert(text(request, "input"), text(request, "context"), wanted(request))) {
            segments.push_back({{"reading", toU8(s.reading)}, {"candidates", strings(s.candidates)}});
        }
        return {{"segments", segments}};
    }
    if (path == "/api/segment-candidates") {
        std::u32string output;
        auto candidates =
            segmentCandidates(text(request, "input"), text(request, "context"), wanted(request), &output);
        return {{"candidates", strings(candidates)}, {"output", toU8(output)}};
    }
    if (path == "/api/convert") {
        std::u32string output = convert(text(request, "input"), text(request, "context"));
        return {{"candidates", strings({output})}, {"output", toU8(output)}};
    }
    return nlohmann::json::array();
}
} // namespace llmime::conversion
