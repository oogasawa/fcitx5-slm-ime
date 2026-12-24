#pragma once
/**
 * @file
 * Romaji to hiragana conversion, UTF-8 helpers, and the cursor of the reading while the user is still typing.
 * Kept apart from the engine so that they can be tested without fcitx5 (src/test/cpp/romaji-test.cpp).
 *
 * Every function is pure and may be called from any thread. The UTF-8 helpers take valid UTF-8 only.
 */
#include <cstddef>
#include <string>
#include <utility>
#include <vector>

namespace llmime {

/**
 * The romaji to hiragana conversion table: a spelling of at most 4 letters and the kana it gives.
 *
 * The order of the entries does not matter: {@link llmime::romajiToHiragana} looks for the longest spelling first, by
 * exact equality. Several spellings may give the same kana (si, shi). The small kana can be typed with the x- and l-
 * prefixes, as in MS-IME.
 */
inline const std::vector<std::pair<std::string, std::string>> romajiTable = {
    // Consonant plus y or h (kya, sha, ...), j and z spellings, and the first of two letters
    {"kya", "きゃ"}, {"kyi", "きぃ"}, {"kyu", "きゅ"}, {"kye", "きぇ"}, {"kyo", "きょ"},
    {"sha", "しゃ"}, {"shi", "し"}, {"shu", "しゅ"}, {"she", "しぇ"}, {"sho", "しょ"},
    {"sya", "しゃ"}, {"syi", "しぃ"}, {"syu", "しゅ"}, {"sye", "しぇ"}, {"syo", "しょ"},
    {"cha", "ちゃ"}, {"chi", "ち"}, {"chu", "ちゅ"}, {"che", "ちぇ"}, {"cho", "ちょ"},
    {"cya", "ちゃ"}, {"cyi", "ちぃ"}, {"cyu", "ちゅ"}, {"cye", "ちぇ"}, {"cyo", "ちょ"},
    {"tya", "ちゃ"}, {"tyi", "ちぃ"}, {"tyu", "ちゅ"}, {"tye", "ちぇ"}, {"tyo", "ちょ"},
    {"nya", "にゃ"}, {"nyi", "にぃ"}, {"nyu", "にゅ"}, {"nye", "にぇ"}, {"nyo", "にょ"},
    {"hya", "ひゃ"}, {"hyi", "ひぃ"}, {"hyu", "ひゅ"}, {"hye", "ひぇ"}, {"hyo", "ひょ"},
    {"mya", "みゃ"}, {"myi", "みぃ"}, {"myu", "みゅ"}, {"mye", "みぇ"}, {"myo", "みょ"},
    {"rya", "りゃ"}, {"ryi", "りぃ"}, {"ryu", "りゅ"}, {"rye", "りぇ"}, {"ryo", "りょ"},
    {"gya", "ぎゃ"}, {"gyi", "ぎぃ"}, {"gyu", "ぎゅ"}, {"gye", "ぎぇ"}, {"gyo", "ぎょ"},
    {"ja", "じゃ"}, {"ji", "じ"}, {"ju", "じゅ"}, {"je", "じぇ"}, {"jo", "じょ"},
    {"jya", "じゃ"}, {"jyi", "じぃ"}, {"jyu", "じゅ"}, {"jye", "じぇ"}, {"jyo", "じょ"},
    {"dya", "ぢゃ"}, {"dyi", "ぢぃ"}, {"dyu", "ぢゅ"}, {"dye", "ぢぇ"}, {"dyo", "ぢょ"},
    {"zya", "じゃ"}, {"zyi", "じぃ"}, {"zyu", "じゅ"}, {"zye", "じぇ"}, {"zyo", "じょ"},
    {"bya", "びゃ"}, {"byi", "びぃ"}, {"byu", "びゅ"}, {"bye", "びぇ"}, {"byo", "びょ"},
    {"pya", "ぴゃ"}, {"pyi", "ぴぃ"}, {"pyu", "ぴゅ"}, {"pye", "ぴぇ"}, {"pyo", "ぴょ"},
    {"tsu", "つ"}, {"dzu", "づ"},
    // Foreign sounds (fa, va, tha, ...), then the plain syllables, n, vowels
    {"fa", "ふぁ"}, {"fi", "ふぃ"}, {"fu", "ふ"}, {"fe", "ふぇ"}, {"fo", "ふぉ"},
    {"va", "ゔぁ"}, {"vi", "ゔぃ"}, {"vu", "ゔ"}, {"ve", "ゔぇ"}, {"vo", "ゔぉ"},
    {"tha", "てぁ"}, {"thi", "てぃ"}, {"thu", "てゅ"}, {"the", "てぇ"}, {"tho", "てょ"},
    {"dha", "でぁ"}, {"dhi", "でぃ"}, {"dhu", "でゅ"}, {"dhe", "でぇ"}, {"dho", "でょ"},
    {"twa", "とぁ"}, {"twi", "とぃ"}, {"twu", "とぅ"}, {"twe", "とぇ"}, {"two", "とぉ"},
    {"dwa", "どぁ"}, {"dwi", "どぃ"}, {"dwu", "どぅ"}, {"dwe", "どぇ"}, {"dwo", "どぉ"},
    {"wha", "うぁ"}, {"whi", "うぃ"}, {"whu", "う"}, {"whe", "うぇ"}, {"who", "うぉ"},
    {"qya", "くゃ"}, {"qyi", "くぃ"}, {"qyu", "くゅ"}, {"qye", "くぇ"}, {"qyo", "くょ"},
    {"qa", "くぁ"}, {"qi", "くぃ"}, {"qe", "くぇ"}, {"qo", "くぉ"},
    {"gwa", "ぐぁ"}, {"gwi", "ぐぃ"}, {"gwu", "ぐぅ"}, {"gwe", "ぐぇ"}, {"gwo", "ぐぉ"},
    {"tsa", "つぁ"}, {"tsi", "つぃ"}, {"tse", "つぇ"}, {"tso", "つぉ"},
    {"ka", "か"}, {"ki", "き"}, {"ku", "く"}, {"ke", "け"}, {"ko", "こ"},
    {"sa", "さ"}, {"si", "し"}, {"su", "す"}, {"se", "せ"}, {"so", "そ"},
    {"ta", "た"}, {"ti", "ち"}, {"tu", "つ"}, {"te", "て"}, {"to", "と"},
    {"na", "な"}, {"ni", "に"}, {"nu", "ぬ"}, {"ne", "ね"}, {"no", "の"},
    {"ha", "は"}, {"hi", "ひ"}, {"hu", "ふ"}, {"he", "へ"}, {"ho", "ほ"},
    {"ma", "ま"}, {"mi", "み"}, {"mu", "む"}, {"me", "め"}, {"mo", "も"},
    {"ya", "や"}, {"yi", "い"}, {"yu", "ゆ"}, {"ye", "いぇ"}, {"yo", "よ"},
    {"ra", "ら"}, {"ri", "り"}, {"ru", "る"}, {"re", "れ"}, {"ro", "ろ"},
    {"wa", "わ"}, {"wi", "ゐ"}, {"we", "ゑ"}, {"wo", "を"},
    {"ga", "が"}, {"gi", "ぎ"}, {"gu", "ぐ"}, {"ge", "げ"}, {"go", "ご"},
    {"za", "ざ"}, {"zi", "じ"}, {"zu", "ず"}, {"ze", "ぜ"}, {"zo", "ぞ"},
    {"da", "だ"}, {"di", "ぢ"}, {"du", "づ"}, {"de", "で"}, {"do", "ど"},
    {"ba", "ば"}, {"bi", "び"}, {"bu", "ぶ"}, {"be", "べ"}, {"bo", "ぼ"},
    {"pa", "ぱ"}, {"pi", "ぴ"}, {"pu", "ぷ"}, {"pe", "ぺ"}, {"po", "ぽ"},
    {"nn", "ん"}, {"n'", "ん"},
    {"a", "あ"}, {"i", "い"}, {"u", "う"}, {"e", "え"}, {"o", "お"},
    // Small kana (x- and l- prefixes, both supported like MS-IME)
    {"xya", "ゃ"}, {"xyu", "ゅ"}, {"xyo", "ょ"}, {"xtu", "っ"}, {"xtsu", "っ"},
    {"lya", "ゃ"}, {"lyu", "ゅ"}, {"lyo", "ょ"}, {"ltu", "っ"}, {"ltsu", "っ"},
    {"xa", "ぁ"}, {"xi", "ぃ"}, {"xu", "ぅ"}, {"xe", "ぇ"}, {"xo", "ぉ"},
    {"la", "ぁ"}, {"li", "ぃ"}, {"lu", "ぅ"}, {"le", "ぇ"}, {"lo", "ぉ"},
    {"xwa", "ゎ"}, {"lwa", "ゎ"}, {"xke", "ヶ"}, {"xka", "ヵ"},
    {"-", "ー"},
    // Punctuation
    {",", "、"}, {".", "。"},
    {"!", "！"}, {"?", "？"},
    {"/", "・"}, {"~", "〜"},
    {"[", "「"}, {"]", "」"},
    {"{", "｛"}, {"}", "｝"},
    {"(", "（"}, {")", "）"},
};

/**
 * Tells whether a letter, typed twice in a row, makes a small っ: a consonant letter other than n.
 *
 * @param c the letter as a byte
 * @return true for a lower case ASCII letter other than a, i, u, e, o and n; false for everything else, including
 *         upper case letters and symbols
 */
inline bool isDoubledConsonant(char c) {
    return c >= 'a' && c <= 'z' && c != 'a' && c != 'i' && c != 'u' && c != 'e' && c != 'o' && c != 'n';
}

/**
 * Converts a romaji string to hiragana.
 *
 * The same consonant letter twice gives っ for the first of them ("kka" gives っか). An n before a letter that is not a
 * vowel or y, or at the end of the input, gives ん. A character that is no part of a spelling in
 * {@link llmime::romajiTable} (upper case letters, digits, symbols not in the table) is copied as it is.
 *
 * @param input the typed letters, in ASCII
 * @return the hiragana in UTF-8; an empty string for an empty input. A letter that waits for the rest of its kana
 *         (the k at the end of "ka" typed to k) stays as the letter.
 */
inline std::string romajiToHiragana(const std::string &input) {
    std::string result;
    size_t i = 0;
    while (i < input.size()) {
        // Handle double consonant (sokuon): the same consonant letter twice. Only a letter: "400" stays 400, and
        // ".." stays two full stops.
        if (i + 1 < input.size() && input[i] == input[i + 1] && isDoubledConsonant(input[i])) {
            result += "っ";
            i++;
            continue;
        }

        bool found = false;
        // Try longest match first (4 chars, then 3, then 2, then 1)
        for (int len = 4; len >= 1; len--) {
            if (i + len > input.size()) continue;
            std::string sub = input.substr(i, len);
            for (const auto &[romaji, kana] : romajiTable) {
                if (sub == romaji) {
                    result += kana;
                    i += len;
                    found = true;
                    break;
                }
            }
            if (found) break;
        }
        if (!found) {
            // Handle 'n' before non-vowel or end of string
            if (input[i] == 'n' &&
                (i + 1 >= input.size() ||
                 (input[i + 1] != 'a' && input[i + 1] != 'i' &&
                  input[i + 1] != 'u' && input[i + 1] != 'e' &&
                  input[i + 1] != 'o' && input[i + 1] != 'y'))) {
                result += "ん";
                i++;
            } else {
                // Pass through unchanged
                result += input[i];
                i++;
            }
        }
    }
    return result;
}

/**
 * Gives the bytes of the shown text that lie before a romaji position, when that position is on the border of a kana.
 *
 * What the first i letters show is the beginning of what the whole input shows. In "kaki" the positions 0, 2 and 4
 * are borders; 1 (k|aki) and 3 are not. The first of two equal consonant letters is a っ, which ends at its own
 * border: in "kka" the positions 0, 1 and 3 are borders, and 2 (k|a) is not.
 *
 * @param input the typed letters
 * @param whole the hiragana of the whole input, as {@link llmime::romajiToHiragana} gives it
 * @param i the position in {@code input}, from 0 to its length; a larger one is taken as the end
 * @return the number of bytes of {@code whole} before the position; -1 where {@code i} is not on the border of a kana
 */
inline int kanaBorderBytes(const std::string &input, const std::string &whole, size_t i) {
    if (i == 0) {
        return 0;
    }
    if (i >= input.size()) {
        return static_cast<int>(romajiToHiragana(input.substr(0, i)).size());
    }
    const std::string shown = romajiToHiragana(input.substr(0, i));
    if (whole.compare(0, shown.size(), shown) == 0) {
        return static_cast<int>(shown.size());
    }
    if (input[i - 1] == input[i] && isDoubledConsonant(input[i])) {
        const int before = kanaBorderBytes(input, whole, i - 1);
        if (before >= 0) {
            return before + static_cast<int>(std::string("っ").size());
        }
    }
    return -1;
}

/**
 * Tells whether the cursor at a romaji position is on the border of a kana.
 *
 * @param input the typed letters
 * @param whole the hiragana of the whole input
 * @param i the position of the cursor in {@code input}
 * @return true if {@link llmime::kanaBorderBytes} gives a number for the position
 */
inline bool isKanaBoundary(const std::string &input, const std::string &whole, size_t i) {
    return kanaBorderBytes(input, whole, i) >= 0;
}

/**
 * Gives the bytes of the shown text that lie before each position of the romaji input.
 *
 * In "nn" the positions 1 and 2 both lie behind the one shown ん.
 *
 * @param input the typed letters
 * @return one number per position from 0 to the length of {@code input} (so one more than its length), as
 *         {@link llmime::kanaBorderBytes} gives it; -1 where the position is not on the border of a kana
 */
inline std::vector<int> shownBytesAt(const std::string &input) {
    const std::string whole = romajiToHiragana(input);
    std::vector<int> bytes(input.size() + 1, -1);
    for (size_t i = 0; i <= input.size(); i++) {
        bytes[i] = kanaBorderBytes(input, whole, i);
    }
    return bytes;
}

/**
 * Gives the start of the kana that holds the cursor: the cursor itself when it is on the border of a kana, else the
 * border before it.
 *
 * @param input the typed letters
 * @param cursor the position of the cursor in {@code input}; a position past the end is taken as the end
 * @return a position in {@code input}, never after the cursor
 */
inline size_t kanaStart(const std::string &input, size_t cursor) {
    const std::vector<int> bytes = shownBytesAt(input);
    size_t start = cursor > input.size() ? input.size() : cursor;
    while (start > 0 && bytes[start] < 0) {
        start--;
    }
    return start;
}

/**
 * Moves the cursor by one kana.
 *
 * Of the positions that lie at the same shown place, the one farthest to the right is taken. To the left of a cursor
 * inside a kana means to the left of where it is shown, the start of that kana.
 *
 * @param input the typed letters
 * @param cursor the position of the cursor in {@code input}
 * @param direction -1 to move left; any other value moves right
 * @return the new position in the romaji input; 0 when there is no kana to the left, the length of {@code input} when
 *         there is none to the right
 */
inline size_t movedByOneKana(const std::string &input, size_t cursor, int direction) {
    const std::vector<int> bytes = shownBytesAt(input);
    if (direction < 0) {
        cursor = kanaStart(input, cursor);
    }
    const int here = bytes[cursor > input.size() ? input.size() : cursor];
    int target = -1;
    if (direction < 0) {
        for (size_t i = 0; i < cursor && i < bytes.size(); i++) {
            if (bytes[i] >= 0 && bytes[i] < here) {
                target = bytes[i];            // grows with i, so the last one is the nearest
            }
        }
        if (target < 0) {
            return 0;
        }
    } else {
        for (size_t i = cursor + 1; i < bytes.size(); i++) {
            if (bytes[i] > here) {
                target = bytes[i];
                break;
            }
        }
        if (target < 0) {
            return input.size();
        }
    }
    size_t result = 0;
    for (size_t i = 0; i < bytes.size(); i++) {
        if (bytes[i] == target) {
            result = i;
        }
    }
    return result;
}

/**
 * Gives where the cursor is shown, as a byte offset in the hiragana of the whole input.
 *
 * A cursor that is not on the border of a kana (the k of k|a) is shown at the border before it.
 *
 * @param input the typed letters
 * @param cursor the position of the cursor in {@code input}; a position past the end is taken as the end
 * @return the byte offset in {@link llmime::romajiToHiragana} of {@code input}
 */
inline int shownCursorBytes(const std::string &input, size_t cursor) {
    const std::vector<int> bytes = shownBytesAt(input);
    if (cursor > input.size()) {
        cursor = input.size();
    }
    for (size_t i = cursor + 1; i > 0; i--) {
        if (bytes[i - 1] >= 0) {
            return bytes[i - 1];
        }
    }
    return 0;
}

/**
 * Counts the characters of a UTF-8 string.
 *
 * The length of each character is taken from its first byte; the bytes are not checked, so a string that is not valid
 * UTF-8 gives a count that means little. The time is proportional to the length of the string.
 *
 * @param s the string, in valid UTF-8
 * @return the number of characters (code points), not bytes
 */
inline size_t utf8CharCount(const std::string &s) {
    size_t count = 0;
    for (size_t i = 0; i < s.size(); ) {
        unsigned char c = s[i];
        if (c < 0x80) i += 1;
        else if (c < 0xE0) i += 2;
        else if (c < 0xF0) i += 3;
        else i += 4;
        count++;
    }
    return count;
}

/**
 * Cuts characters from a UTF-8 string by character position.
 *
 * @param s the string, in valid UTF-8
 * @param start the index of the first character to take, in characters, not bytes; at or past the end gives an empty
 *        string
 * @param count the number of characters to take; fewer are taken when the string ends first
 * @return the characters, as a new string
 */
inline std::string utf8Substr(const std::string &s, size_t start, size_t count) {
    size_t charIdx = 0;
    size_t byteStart = 0;
    // Find byte offset for 'start' characters
    for (size_t i = 0; i < s.size() && charIdx < start; ) {
        unsigned char c = s[i];
        if (c < 0x80) i += 1;
        else if (c < 0xE0) i += 2;
        else if (c < 0xF0) i += 3;
        else i += 4;
        charIdx++;
        byteStart = i;
    }
    // Find byte length for 'count' characters
    size_t charsRead = 0;
    size_t byteEnd = byteStart;
    for (size_t i = byteStart; i < s.size() && charsRead < count; ) {
        unsigned char c = s[i];
        if (c < 0x80) i += 1;
        else if (c < 0xE0) i += 2;
        else if (c < 0xF0) i += 3;
        else i += 4;
        charsRead++;
        byteEnd = i;
    }
    return s.substr(byteStart, byteEnd - byteStart);
}
} // namespace llmime
