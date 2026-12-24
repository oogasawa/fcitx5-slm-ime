#pragma once
/**
 * @file
 * The text the user committed in one input context, kept by the engine. It stands for the text before the cursor
 * when the application does not tell it, and it tells whether the last commit can be taken back. Kept apart from the
 * engine so that it can be tested without fcitx5 (src/test/cpp/committed-text-test.cpp).
 *
 * Every function is pure and may be called from any thread; the engine keeps the string itself, one per input context.
 */
#include "romaji.h"

#include <string>

namespace llmime {

/**
 * Gives the committed text after Enter was pressed with no reading and no conversion: nothing.
 *
 * Enter then goes to the application, which sends the message or starts a new line, and what was committed is not
 * what is before the cursor.
 *
 * The argument, the committed text so far, is not used.
 *
 * @return the empty string
 */
inline std::string committedAfterBareEnter(const std::string & /*committed*/) {
    return "";
}

/**
 * Gives the committed text after the input context lost the focus: nothing.
 *
 * An application that does not tell the text around the cursor (a browser) gives the engine no other sign that the
 * field was left or that its text was sent; the focus moves out and in when the page redraws the field and when the
 * user goes to another field.
 *
 * The argument, the committed text so far, is not used.
 *
 * @return the empty string
 */
inline std::string committedAfterFocusOut(const std::string & /*committed*/) {
    return "";
}

/**
 * Tells whether {@code s} ends with {@code suffix}.
 *
 * An empty suffix is not taken as an end, because there is nothing to take back.
 *
 * @param s the text to look at, in bytes of UTF-8
 * @param suffix the text expected at the end of {@code s}
 * @return true if {@code suffix} is not empty and is the last bytes of {@code s}; false otherwise
 */
inline bool endsWithText(const std::string &s, const std::string &suffix) {
    return !suffix.empty() && s.size() >= suffix.size() &&
           s.compare(s.size() - suffix.size(), suffix.size(), suffix) == 0;
}

/**
 * Cuts the last {@code chars} characters from a UTF-8 string; a character is never cut.
 *
 * @param s the UTF-8 string
 * @param chars the number of characters (not bytes) to keep; 0 gives the empty string
 * @return the last {@code chars} characters of {@code s}, or all of {@code s} when it is not longer
 */
inline std::string lastChars(const std::string &s, size_t chars) {
    size_t total = utf8CharCount(s);
    if (total <= chars) {
        return s;
    }
    return utf8Substr(s, total - chars, chars);
}

/**
 * Gives the committed text after {@code text} was committed: the two joined, cut to the last {@code chars}
 * characters.
 *
 * @param committed the committed text so far
 * @param text the text that was just committed
 * @param chars the most characters (not bytes) to keep, as in {@link llmime::lastChars}
 * @return the new committed text
 */
inline std::string appendCommitted(const std::string &committed, const std::string &text, size_t chars) {
    return lastChars(committed + text, chars);
}

/**
 * Gives the committed text after the reading was committed as it is shown.
 *
 * When nothing was converted (what is shown is the reading itself), the text is not kept: kana that the user did not
 * convert would teach the model to answer kana (the text before the cursor decides what it answers). When the shown
 * text has a live conversion in it, it is the model's answer and is kept like any converted commit.
 *
 * @param committed the committed text so far
 * @param shown the text that is committed
 * @param reading the reading as typed, in kana
 * @param chars the most characters (not bytes) to keep, as in {@link llmime::lastChars}
 * @return {@code committed} unchanged if {@code shown} equals {@code reading}; otherwise the result of
 *         {@link llmime::appendCommitted}
 */
inline std::string committedAfterReading(const std::string &committed, const std::string &shown,
                                         const std::string &reading, size_t chars) {
    return shown == reading ? committed : appendCommitted(committed, shown, chars);
}

/**
 * Cuts {@code suffix} off the end of {@code s}.
 *
 * @param s the text to cut
 * @param suffix the text to take off; an empty suffix takes nothing off, as in {@link llmime::endsWithText}
 * @return {@code s} without {@code suffix} at its end; {@code s} as it is when it does not end with {@code suffix}
 */
inline std::string withoutEnd(const std::string &s, const std::string &suffix) {
    return endsWithText(s, suffix) ? s.substr(0, s.size() - suffix.size()) : s;
}
} // namespace llmime
