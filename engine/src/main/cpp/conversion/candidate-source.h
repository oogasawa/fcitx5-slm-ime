#pragma once
/**
 * @file
 * Where the alternatives to the model's conversion of one bunsetsu come from.
 *
 * The model gives one answer. When it is wrong, the user picks another candidate for that bunsetsu. The candidates
 * are made from the reading of the bunsetsu by a dictionary-based converter, so that rare words, single kanji and
 * proper nouns, which the model is weak at, can still be reached. The source can be replaced (Anthy on Linux, a
 * dictionary of its own elsewhere).
 */
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace llmime::conversion {

/**
 * The interface of a source of candidates; one implementation per dictionary-based converter.
 *
 * {@code Converter} owns one source and calls {@code candidates} for the reading of each bunsetsu. Whether several
 * threads may call it at once is for the implementation to say.
 */
class CandidateSource {
public:
    /** Virtual so that a source can be deleted through this interface. */
    virtual ~CandidateSource() = default;
    /**
     * Returns the candidates for the reading of one bunsetsu, best first, without duplicates.
     *
     * @param reading the hiragana of one bunsetsu
     * @param limit how many candidates are wanted at most
     * @return at most {@code limit} candidates; empty when there are none
     */
    virtual std::vector<std::u32string> candidates(const std::u32string &reading, size_t limit) = 0;
};

/**
 * Anthy, called through libanthy. Anthy cuts the text it is given into bunsetsu by itself. The first candidate is
 * Anthy's own conversion of the whole reading, its bunsetsu joined: it reaches a word like 天気 even when the model
 * gave a reading of several words as one piece. The others are the candidates of the reading taken as one bunsetsu:
 * the first segment is stretched until it covers the whole reading, and its candidates are read. One instance holds
 * one Anthy context; calls are serialised.
 *
 * Any thread may call {@code candidates}: a mutex lets one call at a time use the context. The object is not
 * copyable (it holds a mutex).
 */
class AnthyCandidates : public CandidateSource {
    /** The Anthy context ({@code anthy_context_t}), kept as {@code void*} so that this header needs no Anthy header. */
    void *context_ = nullptr;
    /** Held by {@code candidates} while it uses the Anthy context. */
    std::mutex mutex_;
public:
    /**
     * Starts Anthy and makes its context, set to UTF-8.
     *
     * @throws std::runtime_error if {@code anthy_init} or {@code anthy_create_context} fails
     */
    AnthyCandidates();
    /** Releases the Anthy context. */
    ~AnthyCandidates() override;
    /**
     * Returns Anthy's candidates for a reading, as described for the class. The first is Anthy's own conversion of
     * the whole reading; a candidate that is empty or has a small kana where no kana can carry it
     * ({@code hasStraySmallKana}) is left out. The time is that of Anthy, which grows with the length of the reading.
     *
     * @param reading the hiragana of one bunsetsu
     * @param limit how many candidates are wanted at most; 0 gives none. Anthy's own conversion is taken first
     *        whatever the limit, then the candidates of the stretched segment are added until there are
     *        {@code limit}.
     * @return at most {@code limit} candidates, without duplicates; empty for an empty reading, for a reading with
     *         nine or more digits in a row (Anthy would take seconds to hours for it), and when Anthy rejects the
     *         reading or finds no segment
     */
    std::vector<std::u32string> candidates(const std::u32string &reading, size_t limit) override;
};
} // namespace llmime::conversion
