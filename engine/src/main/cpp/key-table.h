#pragma once
/**
 * @file
 * The table of the key bindings that slm-ime-keys shows in a browser: every operation with the keys in effect and the
 * keys of the Default, MS-IME and ATOK profiles. Kept apart from fcitx5 so that it can be tested
 * (src/test/cpp/key-table-test.cpp); the caller gives the translated texts and the names of the keys.
 */
#include "key-actions.h"

#include <functional>
#include <string>
#include <vector>

namespace llmime {

/**
 * The words of the page, already translated. Every string is plain text; the page writer escapes it for HTML.
 */
struct KeyTableText {
    /** The title of the page, also its heading. */
    std::string title;
    /** The header of the column of the operations. */
    std::string operation;
    /** The header of the column of the keys in effect. */
    std::string inEffect;
    /** The text put after the name of the profile in effect. */
    std::string current;
    /** The heading of the group of the operations while typing the reading. */
    std::string typing;
    /** The heading of the group of the operations while converting. */
    std::string converting;
    /** The heading of the group of the operations in both. */
    std::string both;
    /** Translates the labels of the operations and the names of the profiles; it gets the English text. */
    std::function<std::string(const char *)> translate;
};

/**
 * Builds the page that shows the key bindings: a header row, then for each operation a row of its label, the keys in
 * effect and the keys of each profile, with a heading row at each change of group.
 *
 * @param text the translated words of the page
 * @param inEffect the keys in effect of every operation, in the order of {@link llmime::actionInfos}; if it is
 *        shorter, the operations after its end show no keys in effect
 * @param profile the profile in effect; its column is marked as current
 * @param keyName gives the name of a key as the configuration tool shows it; it gets a key as fcitx5 writes it
 * @return the HTML of the whole page, in UTF-8
 */
std::string keyTableHtml(const KeyTableText &text, const std::vector<std::vector<std::string>> &inEffect,
                         KeyProfile profile, const std::function<std::string(const std::string &)> &keyName);
} // namespace llmime
