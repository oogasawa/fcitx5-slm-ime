#pragma once
/**
 * @file
 * The conversion of typed hiragana into kanji-kana text, inside the engine: the model, the reading of every
 * bunsetsu and the candidates of a dictionary.
 *
 * It answers the requests that the engine sent to the conversion server of version 1, with the same JSON, so that
 * the engine changes little (post()). The model is read once; the methods can be called from several threads.
 */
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

/**
 * What a {@code Converter} is built from: the files of the model, the table of hints and the tuning of the candidates.
 */
struct ConverterSettings {
    /**
     * The table of the words given to the model as hints, "reading TAB word [TAB kind [TAB field]]" lines (the user
     * dictionary, which {@code reloadHints()} reads again); empty, a file that does not exist or one that cannot be
     * read: no hints.
     */
    std::string hintsPath;
    /**
     * How many words of the table a typed reading is given as hints at most ({@code kMostHints} in
     * dictionary-hints.h).
     */
    size_t mostHints = kMostHints;
    /**
     * How many dictionary candidates of a bunsetsu the model puts in order; the others stay after them in the order
     * of the dictionary. A larger value costs more scoring by the model for each bunsetsu.
     * Chosen by hand; no measurement is recorded.
     */
    size_t mostScored = 20;
    /**
     * How much the order of the dictionary counts against the scores of the model: a candidate is ranked by its log
     * probability minus this times {@code log(1 + its place in the dictionary's order)}. 0 ranks by the model alone;
     * a larger value keeps the dictionary's order more.
     * Chosen by hand; no measurement is recorded.
     */
    double sourceWeight = 0;
    /** The path of tokenizer.json. */
    std::string tokenizerPath;
    /** The path of the weights file of the model, written by data-processing/src/main/python/export_weights.py. */
    std::string weightsPath;
};

/**
 * Converts typed hiragana with the model, the hints of the user dictionary and the dictionary candidates. See the
 * file comment.
 *
 * The engine builds one and calls it for the live conversion, for Space and for the candidate window. The model and
 * the tokenizer are read once; the methods may be called from several threads (the recent answers, the table of hints
 * and the candidate source each guard themselves). Example: for the input きかいがくしゅうのあるごりずむ the model's
 * conversion is 機械学習|の|アルゴリズム, and {@code segmentConvert} returns the three bunsetsu with the readings
 * きかいがくしゅう, の and あるごりずむ.
 */
class Converter {
public:
    /** One bunsetsu of a conversion: the reading typed for it and its candidates, best first. */
    struct Segment {
        /** The part of the typed text this bunsetsu was made from. */
        std::u32string reading;
        /** The candidates, best first; the first is the model's own answer. */
        std::vector<std::u32string> candidates;
    };
private:

    /** The token of '|' in the vocabulary of the tokenizer. */
    int barId_ = 0;
    /** The words of the user dictionary that a typed reading may be given as hints. */
    HintTable hints_;
    /** The model. */
    model::Transformer model_;
    /**
     * The live conversion and Space ask for the same reading after the same text: the model runs once for both. It
     * keeps the last 32 answers; a larger value keeps more earlier requests.
     * Chosen by hand; no measurement is recorded.
     */
    mutable RecentAnswers recent_{32};
    /** The settings this converter was built with. */
    ConverterSettings settings_;
    /** The dictionary candidates (may be null). */
    std::unique_ptr<CandidateSource> source_;
    /** The tokenizer of the model. */
    Tokenizer tokenizer_;
public:

    /**
     * Reads the model and the tokenizer and the table of hints.
     *
     * A table of hints that exists and cannot be read gives no hints ({@code hintsProblem()} says why). A null source
     * gives no dictionary candidates.
     *
     * @param settings the files and the tuning; copied
     * @param source the dictionary candidates; the converter takes it over; may be null
     * @throws std::runtime_error if the model or the tokenizer cannot be read
     */
    Converter(const ConverterSettings &settings, std::unique_ptr<CandidateSource> source);

    /**
     * Converts the typed text into one candidate for the whole text. The time grows with the number of runs of the
     * model: one for each 64 characters or each stretch between typed '|' signs.
     *
     * @param input the typed hiragana, which may hold '|' to mark the border of bunsetsu; may be empty
     * @param context the text before the cursor; may be empty
     * @return the model's conversion with the borders of the bunsetsu removed (the typed '|' signs are kept); empty
     *         for an empty input
     */
    std::u32string convert(const std::u32string &input, const std::u32string &context);
    /**
     * Returns why the user dictionary gives no hints although its file exists (it could not be read).
     *
     * @return the message; empty when there is no problem
     */
    std::string hintsProblem() const { return hints_.problem(); }

    /**
     * Returns how many times the model was run to convert a reading (an answer kept from an earlier request is not
     * counted).
     *
     * @return the number of runs since the converter was made
     */
    size_t modelRuns() const { return recent_.runs(); }

    /**
     * Answers a request of the engine as the conversion server of version 1 took it. The paths and their JSON are:
     * /api/segment-convert takes {"input", "context", "n"} and gives {"segments": [{"reading", "candidates"}]};
     * /api/segment-candidates takes the same and gives {"candidates", "output"}; /api/convert takes {"input",
     * "context"} and gives {"candidates": [output], "output"}.
     *
     * @param path one of the three paths above
     * @param request the JSON object of the request; a missing or non-string "input" or "context" is taken as empty;
     *        "n" is the number of candidates wanted and counts as at least 50
     * @return the JSON answer; an empty JSON array for any other path
     * @throws any exception that the model or the tokenizer throws
     */
    nlohmann::json post(const std::string &path, const nlohmann::json &request);

    /**
     * Reads the table of hints again ({@code settings.hintsPath}). The conversions that run meanwhile go on with the
     * table they took. May be called from any thread, at any time. (The answers kept from earlier requests are for
     * their own hints, so a changed table needs no clearing.)
     *
     * @return the number of words of the new table; 0 when there is no file
     * @throws std::runtime_error if the file exists and cannot be read; the old table stays
     */
    size_t reloadHints() { return hints_.reload(); }

    /**
     * Returns the candidates of one bunsetsu whose reading is known, the dictionary candidates put in order by the
     * model after the text before the bunsetsu. The first is the model's own conversion of {@code input}; then come
     * the dictionary candidates: those the model scored (at most {@code settings.mostScored}) by their score, the
     * others in the order of the dictionary. A reading longer than 64 characters, or one that holds a typed '|', is
     * converted in pieces and its dictionary candidates are not scored.
     *
     * @param input the typed reading of the bunsetsu; may be empty
     * @param context the text before the bunsetsu; may be empty
     * @param wanted how many dictionary candidates to ask the source for, at most
     * @param output receives the model's own conversion; may be null
     * @return the model's conversion followed by up to {@code wanted} dictionary candidates, without duplicates
     */
    std::vector<std::u32string> segmentCandidates(const std::u32string &input, const std::u32string &context,
                                                  size_t wanted, std::u32string *output = nullptr);
    /**
     * Cuts the typed text into bunsetsu, each with its reading and its candidates (the dictionary candidates in the
     * order of the dictionary: each bunsetsu would cost a run of the model). A bunsetsu whose reading comes out empty
     * is joined to its neighbour (see {@code readTexts}).
     *
     * @param input the typed hiragana; may be empty
     * @param context the text before the cursor; may be empty
     * @param wanted how many dictionary candidates to ask the source for in each bunsetsu, at most
     * @return one {@code Segment} for each bunsetsu, whose readings joined give {@code input}; empty for an empty
     *         input
     */
    std::vector<Segment> segmentConvert(const std::u32string &input, const std::u32string &context, size_t wanted);

    /**
     * Returns the model's conversion, with '|' between the bunsetsu. A typed '|' in the input is given back as the
     * character U+001E, a bunsetsu of its own (see {@code translateKeepingBars}); {@code modelSegments} turns it back
     * into '|'. A reading longer than 64 characters is converted in pieces, each after the text before it.
     *
     * @param input the typed hiragana; may be empty
     * @param context the text before the cursor; may be empty
     * @return the conversion. For a reading in pieces, or with a typed '|', each piece is passed through
     *         {@code covered}, which puts back characters that the model left out at its end; a short reading is
     *         not, and {@code modelSegments} does it later.
     */
    std::u32string translate(const std::u32string &input, const std::u32string &context) const;
private:
    /**
     * Returns the model's conversion of a reading short enough for one run, with the words of its hints put in
     * ({@code substituteHints}). The model's answer for the same source (the same hints too) is kept from an earlier
     * request ({@code recent_}).
     *
     * @param input the typed hiragana, at most 64 characters, without '|'
     * @param context the text before the cursor
     * @param memory receives the encoded source, for the scores of the dictionary candidates; may be null, and then
     *        the source is encoded only if no answer is kept
     * @return the conversion, with '|' between the bunsetsu
     */
    std::u32string run(const std::u32string &input, const std::u32string &context,
                       std::shared_ptr<const model::Transformer::Memory> *memory = nullptr) const;
    /**
     * Returns the source of the model, with the hints of the dictionary in front when there are any.
     *
     * @param input the typed hiragana
     * @param context the text before the cursor
     * @param hints receives the hints written into the source; may be null
     * @return the ids of the source, ending with the id of [EOS]
     */
    std::vector<int> sourceIds(const std::u32string &input, const std::u32string &context,
                               std::vector<Hint> *hints = nullptr) const;
    /**
     * Returns the model's conversion of the reading whose encoding is {@code memory}, with '|' between the
     * bunsetsu.
     *
     * @param memory the encoded source of {@code input}
     * @param input the typed hiragana; its length (plus one) tells the decoder how long the reading is
     * @return the conversion as text
     */
    std::u32string translate(const model::Transformer::Memory &memory, const std::u32string &input) const;
    /**
     * Puts the model's conversion first and the candidates of the dictionary after it, without duplicates.
     *
     * @param own the model's own conversion
     * @param reading the typed hiragana of the bunsetsu, given to the source
     * @param memory the encoded reading and context, to score the dictionary candidates with; null: not scored, and
     *        the candidates stay in the order of the dictionary
     * @param wanted how many candidates to ask the source for
     * @return {@code own} followed by the dictionary candidates other than {@code own}
     */
    std::vector<std::u32string> withAlternatives(const std::u32string &own, const std::u32string &reading,
                                                 const model::Transformer::Memory *memory, size_t wanted);
};

/**
 * Cuts the model's answer into bunsetsu, with the characters it left out put back ({@code covered}). The typed '|'
 * signs that {@code translateKeepingBars} wrote as U+001E are turned back into '|'.
 *
 * @param input the typed hiragana
 * @param translated the model's answer for {@code input}, with '|' between the bunsetsu
 * @return the bunsetsu, none of them empty; {@code input} alone when the answer has none
 */
std::vector<std::u32string> modelSegments(const std::u32string &input, const std::u32string &translated);

/** A bunsetsu of an answer: the part of the typed reading it was made from, and its text. */
struct ReadText {
    /** The part of the typed reading. */
    std::u32string reading;
    /** The text of the bunsetsu. */
    std::u32string text;
};

/**
 * Gives each bunsetsu of an answer its reading ({@code alignReadings}). A bunsetsu that gets no reading is joined to
 * the one before it (at the start: the one after it), so that each has something to be typed.
 *
 * @param reading the typed hiragana
 * @param texts the bunsetsu of the answer
 * @return the bunsetsu with their readings, none of them with an empty reading; empty when {@code texts} is empty or
 *         no bunsetsu gets a reading
 */
std::vector<ReadText> readTexts(const std::u32string &reading, const std::vector<std::u32string> &texts);

/**
 * Returns the answer of the model for a reading that holds "|", the sign that also divides the bunsetsu of an answer:
 * each stretch between the signs is converted on its own by {@code translate}, and each typed sign is a bunsetsu of
 * the answer, written as U+001E until {@code modelSegments} puts the sign back. Each stretch is passed through
 * {@code covered}.
 *
 * @param input the typed hiragana, which holds '|'
 * @param context the text before the cursor
 * @param translate converts one stretch; its arguments are the stretch and the text before it (the context and the
 *        conversions of the earlier stretches without their '|'); it is not called for an empty stretch
 * @return the answer, with '|' between the bunsetsu and U+001E for each typed '|'
 */
std::u32string translateKeepingBars(
    const std::u32string &input, const std::u32string &context,
    const std::function<std::u32string(const std::u32string &, const std::u32string &)> &translate);

/**
 * Puts back the last characters of a reading that the model left out. The model leaves out the last characters of a
 * reading that ends inside a word: asked to convert せいどがよ it answers 精度が. This puts the characters left out back,
 * as they were typed (精度がよ), only when the answer cannot be explained as the conversion of the whole reading but can
 * be explained, well, as the conversion of the reading without its last one to three characters, and only for an
 * answer of kanji, kana and punctuation.
 *
 * @param reading the typed hiragana
 * @param answer the model's answer, with '|' between the bunsetsu
 * @return {@code answer} with the left-out characters of {@code reading} appended, or {@code answer} unchanged when
 *         it is empty, the reading is shorter than 2 characters, the answer holds other characters, or no case above
 *         applies
 */
std::u32string covered(const std::u32string &reading, const std::u32string &answer);

/**
 * Puts back the number of digits that was typed. The model copies digits one at a time and may lose count when the
 * same digit stands many times in a row: 1000000000 may come out with a zero more, which is another amount.
 *
 * The runs of digits of the reading and of the answer are compared in order. A run of the answer that differs only in
 * how many times a digit is repeated is replaced by the typed one, and a '|' inside it is dropped. Everything else is
 * left alone: digits written for kana (３月 for さんがつ) or by a word of the user dictionary are not typed ones, and
 * nothing is changed when the two texts do not have the same number of runs. Example: for the reading 100000えん and
 * the answer 1000000|円 the result is 100000|円.
 *
 * @param reading the typed text, without '|'
 * @param answer the model's conversion of it, with '|' between the bunsetsu
 * @return the answer with the typed digits; the answer itself when there is nothing to put back
 */
std::u32string typedDigits(const std::u32string &reading, const std::u32string &answer);
} // namespace llmime::conversion
