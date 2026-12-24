#pragma once
// The conversion of typed hiragana into kanji-kana text, inside the engine: the model, the reading of every
// bunsetsu and the candidates of a dictionary.
//
// It answers the requests that the engine sent to the conversion server of version 1, with the same JSON, so that
// the engine changes little (post()). The model is read once; the methods can be called from several threads.
#include "conversion/candidate-source.h"
#include "conversion/dictionary-hints.h"
#include "conversion/recent-answers.h"
#include "conversion/tokenizer.h"
#include "model/transformer.h"

#include <nlohmann/json.hpp>

#include <memory>
#include <functional>
#include <string>
#include <vector>

namespace llmime::conversion {

// What a Converter is built from: the files of the model, the table of hints and the tuning of the candidates.
struct ConverterSettings {
    // the table of the words given to the model as hints, "reading TAB word [TAB kind [TAB field]]" lines (the user
    // dictionary, which reloadHints() reads again); empty, a file that does not exist or one that cannot be read: no hints
    std::string hintsPath;
    // How many words of the table a typed reading is given as hints at most (kMostHints in dictionary-hints.h).
    size_t mostHints = kMostHints;
    size_t mostScored = 20;  // how many dictionary candidates of a bunsetsu the model puts in order
    double sourceWeight = 0; // how much the order of the dictionary counts against the scores of the model
    std::string tokenizerPath; // tokenizer.json
    std::string weightsPath;   // data-processing/src/main/python/export_weights.py
};

// Converts typed hiragana with the model, the hints of the user dictionary and the dictionary candidates. See the
// file comment.
class Converter {
public:
    // One bunsetsu of a conversion: the reading typed for it and its candidates, best first.
    struct Segment {
        std::u32string reading;
        std::vector<std::u32string> candidates;
    };
private:

    // The token of '|' in the vocabulary of the tokenizer
    int barId_ = 0;
    // The words of the user dictionary that a typed reading may be given as hints
    HintTable hints_;
    // The model
    model::Transformer model_;
    // The live conversion and Space ask for the same reading after the same text: the model runs once for both
    mutable RecentAnswers recent_{32};
    // The settings this converter was built with
    ConverterSettings settings_;
    // The dictionary candidates (may be null)
    std::unique_ptr<CandidateSource> source_;
    // The tokenizer of the model
    Tokenizer tokenizer_;
public:

    // Throws std::runtime_error when the model or the tokenizer cannot be read. A table of hints that exists and cannot
    // be read gives no hints (hintsProblem() says why). A null source gives no dictionary candidates.
    Converter(const ConverterSettings &settings, std::unique_ptr<CandidateSource> source);

    // One candidate for the whole text.
    std::u32string convert(const std::u32string &input, const std::u32string &context);
    // Why the user dictionary gives no hints although its file exists (it could not be read); empty when it does.
    std::string hintsProblem() const { return hints_.problem(); }

    // How many times the model was run to convert a reading (an answer kept from an earlier request is not counted).
    size_t modelRuns() const { return recent_.runs(); }

    // The requests of the engine as the conversion server of version 1 took them: /api/segment-convert,
    // /api/segment-candidates, /api/convert.
    nlohmann::json post(const std::string &path, const nlohmann::json &request);

    // Reads the table of hints again (settings.hintsPath) and returns the number of its words. The conversions that
    // run meanwhile go on with the table they took. Throws std::runtime_error when the file cannot be read; the old
    // table stays. May be called from any thread, at any time.
    // (The answers kept from earlier requests are for their own hints, so a changed table needs no clearing.)
    size_t reloadHints() { return hints_.reload(); }

    // The candidates of one bunsetsu whose reading is known, the dictionary candidates put in order by the model
    // after the text before the bunsetsu. `output` gets the text of the model.
    std::vector<std::u32string> segmentCandidates(const std::u32string &input, const std::u32string &context,
                                                  size_t wanted, std::u32string *output = nullptr);
    // The typed text cut into bunsetsu, each with its reading and its candidates (the dictionary candidates in the
    // order of the dictionary: each bunsetsu would cost a run of the model).
    std::vector<Segment> segmentConvert(const std::u32string &input, const std::u32string &context, size_t wanted);

    // The model's conversion, with '|' between the bunsetsu.
    std::u32string translate(const std::u32string &input, const std::u32string &context) const;
private:
    // The model's conversion of a reading short enough for one run, with the words of its hints put in
    // (substituteHints); `memory` gets the encoded source, for the scores of the dictionary candidates. The model's
    // answer for the same source (the same hints too) is kept from an earlier request (recent_).
    std::u32string run(const std::u32string &input, const std::u32string &context,
                       std::shared_ptr<const model::Transformer::Memory> *memory = nullptr) const;
    // The source of the model, with the hints of the dictionary in front when there are any (`hints` gets them).
    std::vector<int> sourceIds(const std::u32string &input, const std::u32string &context,
                               std::vector<Hint> *hints = nullptr) const;
    // The model's conversion of the reading whose encoding is `memory`, with '|' between the bunsetsu.
    std::u32string translate(const model::Transformer::Memory &memory, const std::u32string &input) const;
    // `memory`: the encoded reading and context, to score the dictionary candidates with; null: not scored.
    std::vector<std::u32string> withAlternatives(const std::u32string &own, const std::u32string &reading,
                                                 const model::Transformer::Memory *memory, size_t wanted);
};

// The bunsetsu of the model's answer `translated` for `input`, with the characters it left out put back.
std::vector<std::u32string> modelSegments(const std::u32string &input, const std::u32string &translated);

// A bunsetsu of an answer: the part of the typed reading it was made from, and its text.
struct ReadText {
    std::u32string reading;
    std::u32string text;
};

// The bunsetsu `texts` of an answer for `reading`, each with its reading (alignReadings). A bunsetsu that gets no
// reading is joined to the one before it (at the start: the one after it), so that each has something to be typed.
std::vector<ReadText> readTexts(const std::u32string &reading, const std::vector<std::u32string> &texts);

// The answer of the model for a reading that holds "|", the sign that also divides the bunsetsu of an answer: each
// stretch between the signs is converted on its own by `translate`, and each typed sign is a bunsetsu of the answer,
// written as U+001E until modelSegments puts the sign back.
std::u32string translateKeepingBars(
    const std::u32string &input, const std::u32string &context,
    const std::function<std::u32string(const std::u32string &, const std::u32string &)> &translate);

// The model leaves out the last characters of a reading that ends inside a word: asked to convert せいどがよ it
// answers 精度が. This puts the characters left out back, as they were typed (精度がよ), only when the answer cannot
// be explained as the conversion of the whole reading but can be explained, well, as the conversion of the reading
// without its last one to three characters, and only for an answer of kanji, kana and punctuation.
std::u32string covered(const std::u32string &reading, const std::u32string &answer);
} // namespace llmime::conversion
