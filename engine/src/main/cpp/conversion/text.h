#pragma once
/**
 * @file
 * UTF-8 and UTF-32 strings, and the classes of characters that the conversion tells apart.
 *
 * The conversion works on characters (code points), so its strings are {@code std::u32string}; fcitx5 and the files
 * speak UTF-8. {@code toU32} and {@code toU8} change between the two. The other functions look at one character, or at
 * one string, and are used by the aligner of readings, the dictionary candidates and the checks of the model's answer.
 * All functions are pure, so any thread may call them.
 */
#include <string>

namespace llmime::conversion {

/**
 * Returns the character as NFKC would make it, for the characters the alignment meets: full-width ASCII and the
 * ideographic space. Others are left as they are.
 *
 * @param c a code point
 * @return the ASCII character for a full-width one (U+FF01 to U+FF5E); U+0020 for the ideographic space U+3000;
 *         {@code c} itself for any other code point
 */
inline char32_t foldWidth(char32_t c) {
    if (c >= 0xFF01 && c <= 0xFF5E) {
        return c - 0xFEE0;
    }
    if (c == 0x3000) {
        return U' ';
    }
    return c;
}

/**
 * Tells whether a character is hiragana, including the iteration marks ゝ and ゞ.
 *
 * @param c a code point
 * @return true for U+3041 to U+3096, U+309D and U+309E; false for the prolonged sound mark ー and for any other code
 *         point
 */
inline bool isHiragana(char32_t c) { return (c >= U'ぁ' && c <= U'ゖ') || c == U'ゝ' || c == U'ゞ'; }

/**
 * Tells whether a character is hiragana or katakana, including the prolonged sound mark ー and the iteration marks.
 *
 * @param c a code point
 * @return true for U+3041 to U+3096, U+30A1 to U+30FA, ー, ヽ, ヾ, ゝ and ゞ; false for any other code point, such as
 *         the middle dot ・ and half-width katakana
 */
inline bool isKana(char32_t c) {
    return (c >= U'ぁ' && c <= U'ゖ') || (c >= U'ァ' && c <= U'ヺ') || c == U'ー' || c == U'ヽ' || c == U'ヾ' ||
           c == U'ゝ' || c == U'ゞ';
}

/**
 * Tells whether a small kana (ゃ, ょ, ぁ, ...) in text stands where no kana can carry it: at the start, or after any
 * character that is not kana (a kanji, ASCII, punctuation, ...). A dictionary that converted only the start of a
 * reading gives such text ("気死ゃ" for きしゃ); it is not a word.
 *
 * @param text the candidate text; an empty text has no stray small kana
 * @return true when some small kana of hiragana or katakana is the first character, or follows a character outside
 *         U+3041 to U+30FF or the middle dot ・; false otherwise
 */
inline bool hasStraySmallKana(const std::u32string &text) {
    static const std::u32string small = U"ぁぃぅぇぉゃゅょゎァィゥェォャュョヮ";
    // The two kana blocks without the middle dot ・, which is punctuation
    auto carries = [](char32_t c) { return (c >= 0x3041 && c <= 0x30FF) && c != U'・'; };
    for (size_t i = 0; i < text.size(); i++) {
        if (small.find(text[i]) != std::u32string::npos && (i == 0 || !carries(text[i - 1]))) {
            return true;
        }
    }
    return false;
}

/**
 * Tells whether a character is a CJK ideograph (unified, every extension, compatibility) or the iteration mark 々 or
 * 〆. The ideographs beyond U+FFFF (extension B and later, such as 𠮟 and 𩸽) are in U+20000 to U+323AF.
 *
 * @param c a code point
 * @return true for U+4E00 to U+9FFF, U+3400 to U+4DBF, U+F900 to U+FAFF, U+20000 to U+323AF, 々 and 〆; false for any
 *         other code point, including the number 〇
 */
inline bool isKanji(char32_t c) {
    return (c >= U'一' && c <= U'鿿') || (c >= U'㐀' && c <= U'䶿') || c == U'々' || c == U'〆' ||
           (c >= U'豈' && c <= U'﫿') || (c >= 0x20000 && c <= 0x323AF);
}

/**
 * Returns a katakana as the hiragana with the same sound.
 *
 * @param c a code point
 * @return the hiragana for a katakana from ァ to ヶ (U+30A1 to U+30F6); {@code c} itself for any other character,
 *         including ヷ to ヺ, ヽ, ヾ and ー
 */
inline char32_t toHiragana(char32_t c) { return c >= U'ァ' && c <= U'ヶ' ? c - 0x60 : c; }

/**
 * Decodes UTF-8 into code points; a stray or cut-off byte sequence becomes U+FFFD.
 *
 * The length of a sequence is taken from its first byte alone: the continuation bytes are not checked, and a
 * sequence that is longer than needed, a surrogate or a value above U+10FFFF is passed on as it decodes.
 *
 * @param s the UTF-8 bytes; may be empty
 * @return one code point per sequence. A byte that cannot start a sequence (0x80 to 0xBF, 0xF8 to 0xFF) gives one
 *         U+FFFD; a sequence that is cut off by the end of {@code s} gives one U+FFFD and ends the output.
 */
inline std::u32string toU32(const std::string &s) {
    std::u32string out;
    out.reserve(s.size());
    for (size_t i = 0; i < s.size();) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        char32_t cp;
        size_t n;
        if (c < 0x80) {
            cp = c;
            n = 1;
        } else if ((c >> 5) == 0x6) {
            cp = c & 0x1F;
            n = 2;
        } else if ((c >> 4) == 0xE) {
            cp = c & 0x0F;
            n = 3;
        } else if ((c >> 3) == 0x1E) {
            cp = c & 0x07;
            n = 4;
        } else {
            cp = 0xFFFD;  // a stray byte
            n = 1;
        }
        if (i + n > s.size()) {
            out.push_back(0xFFFD);
            break;
        }
        for (size_t k = 1; k < n; k++) {
            cp = (cp << 6) | (static_cast<unsigned char>(s[i + k]) & 0x3F);
        }
        out.push_back(cp);
        i += n;
    }
    return out;
}

/**
 * Encodes code points as UTF-8.
 *
 * @param s the code points; may be empty. A surrogate or a value above U+10FFFF is not rejected: it is written with
 *          the 3 or 4 byte form its bit pattern gives.
 * @return the UTF-8 bytes, without a terminator
 */
inline std::string toU8(const std::u32string &s) {
    std::string out;
    out.reserve(s.size() * 3);
    for (char32_t cp : s) {
        if (cp < 0x80) {
            out.push_back(static_cast<char>(cp));
        } else if (cp < 0x800) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp < 0x10000) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    return out;
}
} // namespace llmime::conversion
