#pragma once
/**
 * @file
 * Live conversion: once the reading grows long, the engine has it converted on another thread and shows the
 * conversion in place of the reading, so that a long sentence is not a long run of kana until the user presses the
 * convert key. Kept apart from the engine so that it can be tested without fcitx5
 * (src/test/cpp/live-conversion-test.cpp).
 *
 * This file holds only the decisions and the text handling; the engine runs the conversion. Every function is pure
 * and may be called from any thread.
 */
#include "romaji.h"

#include <cstddef>
#include <string>
#include <vector>

namespace llmime {

/**
 * A conversion of the start of the reading: the reading it was made from and the text the conversion (see
 * {@link llm_ime::LocalConversion::post}) gave for it.
 *
 * A conversion with an empty {@code reading} or an empty {@code text} is "no conversion"; see
 * {@link llmime::liveConversionApplies}.
 */
struct LiveConversion {
    /** The start of the reading that was converted, in kana. */
    std::string reading;
    /** The conversion of {@code reading}: the bunsetsu texts joined. */
    std::string text;
};

/**
 * Tells whether a reading ends with a mark that closes a phrase or a sentence (、。，．！？).
 *
 * The user has then finished a part of it, which is worth converting however short it is.
 *
 * @param reading the reading as typed, in UTF-8; the marks are the full-width ones
 * @return true if the last character is one of 、。，．！？; false otherwise, and for an empty reading
 */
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

/**
 * Tells whether a reading ends with a digit and a full stop or a comma, which the next key may make a part of a number
 * (the 3。 of 3.14).
 *
 * @param reading the reading as typed, in UTF-8
 * @return true if the last character is 、 or 。 and the one before it an ASCII digit
 */
inline bool mayBeInsideNumber(const std::string &reading) {
    const size_t mark = std::string("。").size();
    if (reading.size() <= mark) {
        return false;
    }
    const char before = reading[reading.size() - mark - 1];
    const std::string last = reading.substr(reading.size() - mark);
    return before >= '0' && before <= '9' && (last == "。" || last == "、");
}

/**
 * One bunsetsu of the answer of the conversion inside the engine ({@link llm_ime::LocalConversion::post}):
 * its reading and the text the model gives for it.
 */
struct LiveBunsetsu {
    /** The reading of the bunsetsu, in kana. */
    std::string reading;
    /** The text the model gives for the bunsetsu. */
    std::string text;
};

/**
 * Builds the conversion to show for the bunsetsu of an answer.
 *
 * The last bunsetsu is left out, so that it stays kana: the next key the user types can change where it ends and what
 * it is, and a conversion that changes under the user's eyes at each key is worse than the kana. An answer of one
 * bunsetsu, with its last one kept, has nothing to show: the conversion is empty then, and
 * {@link llmime::liveConversionApplies} is false for it.
 *
 * @param bunsetsu the bunsetsu of the answer, in order; may be empty
 * @param keepLast whether the last bunsetsu is left out; false when the reading ends with a punctuation mark, because
 *        the user has finished the phrase and the last bunsetsu is converted too
 * @return the readings and the texts of the used bunsetsu, each joined
 */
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

/**
 * Tells whether the conversion is still one of the start of a reading: the user may have erased into it since.
 *
 * @param reading the reading as it is now
 * @param live the conversion made earlier
 * @return true if {@code live} has a reading and a text and its reading is the start of {@code reading}; false
 *         otherwise
 */
inline bool liveConversionApplies(const std::string &reading, const LiveConversion &live) {
    return !live.reading.empty() && !live.text.empty() && reading.size() >= live.reading.size() &&
           reading.compare(0, live.reading.size(), live.reading) == 0;
}

/**
 * Gives what is shown for a reading: the conversion of its start, then the kana typed after it.
 *
 * @param reading the reading as it is now
 * @param live the conversion made earlier
 * @return the conversion text followed by the rest of the reading; {@code reading} itself when {@code live} does not
 *         apply to it
 */
inline std::string liveShown(const std::string &reading, const LiveConversion &live) {
    if (!liveConversionApplies(reading, live)) {
        return reading;
    }
    return live.text + reading.substr(live.reading.size());
}

/**
 * Tells whether a reading is to be converted now, while the user goes on typing.
 *
 * A conversion is wanted whenever the reading has grown to end with a punctuation mark and holds something before it,
 * and, when {@code every} is not 0, at {@code every} characters and at each {@code every} more. The model takes a
 * conversion at a time, so a conversion asked for every few characters keeps it busy while the user types and makes
 * the convert key wait: by default ({@code every} 0) only the punctuation marks and the pause (see
 * {@link llmime::wantsPausedConversion}) ask for one.
 *
 * @param chars the length of the reading in characters
 * @param askedAt the length in characters at which the last conversion was asked for; 0 when none was
 * @param every the number of characters between two conversions; 0 for none
 * @param punctuated whether the reading ends with a punctuation mark, as {@link llmime::endsWithPunctuation} tells
 * @return true if a conversion is to be asked for; always false when {@code chars} is not more than
 *         {@code askedAt}
 */
inline bool wantsLiveConversion(size_t chars, size_t askedAt, size_t every, bool punctuated = false) {
    if (chars <= askedAt) {
        return false;
    }
    return (punctuated && chars >= 2) || (every != 0 && chars >= every && chars >= askedAt + every);
}

/**
 * Tells whether a reading is to be converted now, the user having stopped typing.
 *
 * It is when the reading has two characters or more (one alone is often a particle, に or を, better left as kana),
 * is not the one already asked for, and does not end with a letter still waiting for the rest of its kana (the k of
 * か).
 *
 * @param reading the reading as it is now, in UTF-8; a last byte below 0x80 means an ASCII letter is left
 * @param askedFor the reading for which a conversion was last asked; empty when none was
 * @return true if a conversion is to be asked for; false for an empty reading
 */
inline bool wantsPausedConversion(const std::string &reading, const std::string &askedFor) {
    if (reading.empty() || reading == askedFor || static_cast<unsigned char>(reading.back()) < 0x80) {
        return false;
    }
    return utf8CharCount(reading) >= 2;
}
} // namespace llmime
