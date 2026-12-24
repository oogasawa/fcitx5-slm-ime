#pragma once
// UTF-8 and UTF-32 strings. The conversion works on characters (code points), so its strings are std::u32string;
// fcitx5 and the files speak UTF-8.
#include <string>

namespace llmime::conversion {

// The character as NFKC would make it, for the characters the alignment meets: full-width ASCII and the
// ideographic space. Others are left as they are.
inline char32_t foldWidth(char32_t c) {
    if (c >= 0xFF01 && c <= 0xFF5E) {
        return c - 0xFEE0;
    }
    if (c == 0x3000) {
        return U' ';
    }
    return c;
}

// Whether `c` is hiragana, including the iteration marks ゝ and ゞ.
inline bool isHiragana(char32_t c) { return (c >= U'ぁ' && c <= U'ゖ') || c == U'ゝ' || c == U'ゞ'; }

// Whether `c` is hiragana or katakana, including the prolonged sound mark ー and the iteration marks.
inline bool isKana(char32_t c) {
    return (c >= U'ぁ' && c <= U'ゖ') || (c >= U'ァ' && c <= U'ヺ') || c == U'ー' || c == U'ヽ' || c == U'ヾ' ||
           c == U'ゝ' || c == U'ゞ';
}

// Whether a small kana (ゃ, ょ, ぁ, ...) in text stands where no kana can carry it: at the start, or after any
// character that is not kana (a kanji, ASCII, punctuation, ...). A dictionary that converted only the start of a
// reading gives such text ("気死ゃ" for きしゃ); it is not a word.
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

// Whether `c` is a CJK ideograph (unified, every extension, compatibility) or the iteration mark 々 or 〆. The
// ideographs beyond U+FFFF (extension B and later, such as 𠮟 and 𩸽) are in U+20000 to U+323AF.
inline bool isKanji(char32_t c) {
    return (c >= U'一' && c <= U'鿿') || (c >= U'㐀' && c <= U'䶿') || c == U'々' || c == U'〆' ||
           (c >= U'豈' && c <= U'﫿') || (c >= 0x20000 && c <= 0x323AF);
}

// `c` as hiragana when it is a katakana (ァ to ヶ); any other character is returned as it is.
inline char32_t toHiragana(char32_t c) { return c >= U'ァ' && c <= U'ヶ' ? c - 0x60 : c; }

// Decodes UTF-8 into code points; a stray or cut-off byte sequence becomes U+FFFD.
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

// Encodes code points as UTF-8.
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
