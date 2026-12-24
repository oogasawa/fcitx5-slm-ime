#pragma once
/**
 * @file
 * The reading of a bunsetsu written in another kind of characters (F6 to F10): hiragana, katakana, half-width
 * katakana, and the typed letters, full-width or not. Kept apart from the engine so that it can be tested without
 * fcitx5 (src/test/cpp/char-kinds-test.cpp).
 *
 * Every function takes and returns UTF-8 strings, is pure, and may be called from any thread.
 */
#include "conversion/text.h"
#include "romaji.h"

#include <map>
#include <string>

namespace llmime {

/**
 * Converts hiragana (and the iteration marks ゝ ゞ) to full-width katakana; other characters stay as they are.
 *
 * @param text UTF-8 text; may be empty
 * @return the converted text, as long in characters as {@code text}; empty if {@code text} is empty
 */
inline std::string hiraganaToKatakana(const std::string &text) {
    std::u32string s = conversion::toU32(text);
    for (char32_t &c : s) {
        if (c >= U'ぁ' && c <= U'ゖ') {
            c += 0x60;
        } else if (c == U'ゝ' || c == U'ゞ') {
            c += 0x60;
        }
    }
    return conversion::toU8(s);
}

/**
 * Tells whether the text is one kanji: one ideograph, or the repetition mark 々 (the candidates of SingleKanji).
 *
 * The ideographs are the code points of CJK Unified Ideographs (U+4E00 to U+9FFF), Extension A (U+3400 to U+4DBF),
 * Compatibility Ideographs (U+F900 to U+FAFF), and the supplementary planes 2 and 3 (U+20000 to U+2FFFF).
 *
 * @param text UTF-8 text
 * @return true if {@code text} is exactly one character and that character is an ideograph or 々; false for empty
 *         text and for text of two or more characters
 */
inline bool isOneKanji(const std::string &text) {
    std::u32string s = conversion::toU32(text);
    if (s.size() != 1) {
        return false;
    }
    char32_t c = s[0];
    return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF) || (c >= 0xF900 && c <= 0xFAFF) ||
           (c >= 0x20000 && c <= 0x2FFFF) || c == U'々';
}

/**
 * Converts full-width katakana (and the iteration marks ヽ ヾ) to hiragana; other characters stay as they are.
 *
 * Half-width katakana and the long vowel mark ー are not changed.
 *
 * @param text UTF-8 text; may be empty
 * @return the converted text, as long in characters as {@code text}
 */
inline std::string katakanaToHiragana(const std::string &text) {
    std::u32string s = conversion::toU32(text);
    for (char32_t &c : s) {
        if ((c >= U'ァ' && c <= U'ヶ') || c == U'ヽ' || c == U'ヾ') {
            c -= 0x60;
        }
    }
    return conversion::toU8(s);
}

/**
 * Writes hiragana back in the letters that type it with {@code romajiTable}: かんじ is kanji, きって is kitte.
 *
 * Each kana is written in its shortest spelling in the table (the first of equally short ones), but し, ち, つ and ふ
 * in the Hepburn spelling (shi, chi, tsu, fu); ん is nn before a vowel, y or n, so that typing the letters again gives
 * the same kana. A run of っ doubles the first letter of what follows the run, once for each っ; when that letter is a
 * vowel, n, or not a lower case letter, or nothing follows, each っ is spelled as the table spells it. Other
 * characters stay as they are.
 *
 * @param hiragana UTF-8 text; katakana in it is taken as hiragana
 * @return the letters; characters that have no spelling in the table are copied as they are
 */
inline std::string kanaToRomaji(const std::string &hiragana) {
    static const std::map<std::u32string, std::string> spelling = [] {
        std::map<std::u32string, std::string> m;
        for (const auto &[romaji, kana] : romajiTable) {
            auto [at, added] = m.emplace(conversion::toU32(kana), romaji);
            if (!added && romaji.size() < at->second.size()) {
                at->second = romaji;
            }
        }
        m[U"し"] = "shi";
        m[U"ち"] = "chi";
        m[U"つ"] = "tsu";
        m[U"ふ"] = "fu";
        return m;
    }();
    const std::u32string s = conversion::toU32(katakanaToHiragana(hiragana));
    auto spelled = [&](size_t i, size_t *length) -> std::string {
        for (size_t n = 2; n >= 1; n--) {
            if (i + n <= s.size()) {
                auto it = spelling.find(s.substr(i, n));
                if (it != spelling.end()) {
                    *length = n;
                    return it->second;
                }
            }
        }
        *length = 1;
        return conversion::toU8(s.substr(i, 1));
    };
    std::string out;
    size_t i = 0;
    while (i < s.size()) {
        size_t length;
        if (s[i] == U'っ') {
            // A run of っ takes the first letter of what follows the whole run, once for each っ
            size_t end = i;
            while (end < s.size() && s[end] == U'っ') {
                end++;
            }
            std::string next = end < s.size() ? spelled(end, &length) : std::string();
            char first = next.empty() ? '\0' : next[0];
            if (first >= 'a' && first <= 'z' && std::string("aiueon").find(first) == std::string::npos) {
                out.append(end - i, first);
                i = end;
                continue;
            }
        }
        if (s[i] == U'ん') {
            std::string next = i + 1 < s.size() ? spelled(i + 1, &length) : std::string();
            out += !next.empty() && std::string("aiueoyn").find(next[0]) != std::string::npos ? "nn" : "n";
            i++;
            continue;
        }
        out += spelled(i, &length);
        i += length;
    }
    return out;
}

/**
 * Gives the next form of letters when the same key is pressed again: lower case, then upper case, then the first
 * letter in upper case, then lower case again.
 *
 * A form that equals the form before it (letters that have no case, or one letter) is skipped.
 *
 * @param lower the letters in lower case
 * @param shown what is shown now; a text that is none of the three forms gives {@code lower}
 * @return the form to show next
 */
inline std::string nextLatinForm(const std::string &lower, const std::string &shown) {
    std::string upper = lower;
    for (char &c : upper) {
        if (c >= 'a' && c <= 'z') {
            c -= 32;
        }
    }
    std::string capital = lower;
    if (!capital.empty() && capital[0] >= 'a' && capital[0] <= 'z') {
        capital[0] -= 32;
    }
    if (shown == lower && upper != lower) {
        return upper;
    }
    if (shown == upper && capital != upper) {
        return capital;
    }
    return lower;
}

/**
 * Converts hiragana and katakana to half-width katakana; the voiced kana take a second character (ガ: ｶﾞ).
 *
 * Characters that have no half-width form stay as they are.
 *
 * @param text UTF-8 text; may be empty
 * @return the converted text; it is longer in characters than {@code text} by the number of voiced and semi-voiced
 *         kana
 */
inline std::string toHalfKatakana(const std::string &text) {
    static const std::u32string full = U"。「」、・ヲァィゥェォャュョッーアイウエオカキクケコサシスセソタチツテトナニヌネノ"
                                       U"ハヒフヘホマミムメモヤユヨラリルレロワン゛゜";
    static const std::u32string voiced = U"ガギグゲゴザジズゼゾダヂヅデドバビブベボ";
    static const std::u32string unvoiced = U"カキクケコサシスセソタチツテトハヒフヘホ";
    static const std::u32string semiVoiced = U"パピプペポ";
    static const std::u32string plain = U"ハヒフヘホ";
    std::u32string out;
    for (char32_t c : conversion::toU32(hiraganaToKatakana(text))) {
        size_t at;
        if ((at = full.find(c)) != std::u32string::npos) {
            out.push_back(0xFF61 + static_cast<char32_t>(at));
        } else if ((at = voiced.find(c)) != std::u32string::npos) {
            out.push_back(0xFF61 + static_cast<char32_t>(full.find(unvoiced[at])));
            out.push_back(U'ﾞ');
        } else if ((at = semiVoiced.find(c)) != std::u32string::npos) {
            out.push_back(0xFF61 + static_cast<char32_t>(full.find(plain[at])));
            out.push_back(U'ﾟ');
        } else if (c == U'ヴ') {
            out.push_back(U'ｳ');
            out.push_back(U'ﾞ');
        } else {
            out.push_back(c);
        }
    }
    return conversion::toU8(out);
}

/**
 * Converts ASCII to full-width forms; the space becomes the ideographic space (U+3000).
 *
 * @param text UTF-8 text; characters outside the printable ASCII range stay as they are
 * @return the converted text, as long in characters as {@code text}
 */
inline std::string toWideLatin(const std::string &text) {
    std::u32string out;
    for (char32_t c : conversion::toU32(text)) {
        if (c == U' ') {
            out.push_back(0x3000);
        } else if (c > 0x20 && c < 0x7F) {
            out.push_back(c + 0xFEE0);
        } else {
            out.push_back(c);
        }
    }
    return conversion::toU8(out);
}
} // namespace llmime
