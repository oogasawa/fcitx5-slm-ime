#pragma once
/**
 * @file
 * Romaji to hiragana conversion, UTF-8 helpers, and the cursor of the reading while the user is still typing.
 * Kept apart from the engine so that they can be tested without fcitx5 (src/test/cpp/romaji-test.cpp).
 *
 * Every function is pure and may be called from any thread. The UTF-8 helpers take valid UTF-8 only.
 */
#include "english-words.h"

#include <algorithm>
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
    {"/", "・"}, {"z/", "・"}, {"~", "〜"},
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

/** A part of a typed reading that is shown as one: a kana, a letter or symbol left as it is, or an English word. */
struct ReadingPart {
    /** The position of its first letter in the typed letters. */
    size_t start;
    /** The number of typed letters. */
    size_t length;
    /** What it shows, in UTF-8. */
    std::string text;
    /** Whether it is an English word of {@link llmime::englishWords}, kept as letters. */
    bool word;
};

/** Tells whether the character is an ASCII digit. */
inline bool isDigit(char c) {
    return c >= '0' && c <= '9';
}

/** Tells whether the character is a lower case ASCII letter. */
inline bool isLower(char c) {
    return c >= 'a' && c <= 'z';
}

/** Tells whether the character is an upper case ASCII letter. */
inline bool isUpper(char c) {
    return c >= 'A' && c <= 'Z';
}

/** Tells whether the character is one of the vowels a, i, u, e and o. */
inline bool isVowel(char c) {
    return c == 'a' || c == 'i' || c == 'u' || c == 'e' || c == 'o';
}

/**
 * Tells whether a comma belongs to the number it is typed in, and so stays as it is: it is between a digit and exactly
 * three digits (1,000). The comma of 3,4 stays a Japanese one (3、4).
 *
 * @param input the typed letters
 * @param i the position of the character
 * @return true if it is such a comma
 */
inline bool isNumberComma(const std::string &input, size_t i) {
    if (input[i] != ',' || i == 0 || !isDigit(input[i - 1])) {
        return false;
    }
    size_t end = i + 1;
    while (end < input.size() && isDigit(input[end])) {
        end++;
    }
    return end - i - 1 == 3;
}

/**
 * Tells whether a small vowel typed with l (the le of "file") follows a letter with which Japanese is written so: ふぁ,
 * てぃ, うぇ, じぇ, とぅ and a long vowel such as ねぇ.
 *
 * @param input the typed letters
 * @param i the position of the l
 * @return true if the small vowel is likely to be meant
 */
inline bool isUsualSmallVowel(const std::string &input, size_t i) {
    const char vowel = input[i + 1];
    const char before = i >= 1 ? input[i - 1] : '\0';
    const char consonant = i >= 2 ? input[i - 2] : '\0';
    if (!isVowel(before)) {
        return false;
    }
    if (before == vowel) {
        return true;
    }
    switch (before) {
    case 'u':
        return vowel != 'u';
    case 'e':
        return vowel == 'i' && (consonant == 't' || consonant == 'd');
    case 'o':
        return vowel == 'u' && (consonant == 't' || consonant == 'd');
    case 'i':
        return vowel == 'e' && (consonant == 'h' || consonant == 'j' || consonant == 's' || consonant == 't' ||
                                consonant == 'z');
    default:
        return false;
    }
}

/** The costs by which {@link llmime::readingParts} chooses between kana and English words: the lowest sum is taken. */
struct ReadingCost {
    /** A lower case consonant letter that becomes no kana: the sign of an English word, or of a slip. */
    static constexpr int kLetter = 1000;
    /** A single upper case letter before a lower case one: "Python", but also "Asan" (Aさん). */
    static constexpr int kCapital = 150;
    /** A small vowel typed with l where Japanese has none. */
    static constexpr int kSmallVowel = 200;
    /** An English word. */
    static constexpr int kWord = 100;
    /** A vowel after a word that ends with a consonant: "testsuru" is test and suru, not tests and uru. */
    static constexpr int kVowelAfterWord = 50;
    /** A word of less than five letters with a capital: it costs more than the capital alone, as "Ban" is B案. */
    static constexpr int kShortCapitalized = 60;
    /** A word after a kana that is a particle and another word: "koredetest" is これ, で and test, not detest. */
    static constexpr int kParticleInWord = 10;
};

/**
 * Gives the part that starts at a position when no English word does.
 *
 * @param input the typed letters
 * @param i the position, inside {@code input}
 * @param pending the position from which the letters still wait for the rest of their kana; the length of
 *        {@code input} when none do
 * @param[out] cost how little the part looks like Japanese; 0 for a kana, a digit or a symbol
 * @return the part, of one letter or more
 */
inline ReadingPart kanaPart(const std::string &input, size_t i, size_t pending, int &cost) {
    cost = 0;
    const size_t left = input.size() - i;
    if (isNumberComma(input, i)) {
        return {i, 1, input.substr(i, 1), false};
    }
    // The same consonant letter twice. Only a letter: "400" stays 400, and ".." stays two full stops.
    if (left > 1 && input[i] == input[i + 1] && isDoubledConsonant(input[i])) {
        if (left > 2 && input[i + 2] == input[i]) {
            cost = ReadingCost::kLetter;    // the www of an address
        }
        return {i, 1, "っ", false};
    }
    // The longest spelling first
    for (size_t length = 4; length >= 1; length--) {
        if (length > left) {
            continue;
        }
        for (const auto &[romaji, kana] : romajiTable) {
            if (romaji.size() == length && input.compare(i, length, romaji) == 0) {
                if (length == 2 && input[i] == 'l' && !isUsualSmallVowel(input, i)) {
                    cost = ReadingCost::kSmallVowel;
                }
                return {i, length, kana, false};
            }
        }
    }
    // An n before a letter that is not a vowel or y, or at the end
    if (input[i] == 'n' && (left == 1 || (!isVowel(input[i + 1]) && input[i + 1] != 'y'))) {
        return {i, 1, "ん", false};
    }
    if (isLower(input[i]) && i < pending) {
        cost = ReadingCost::kLetter;
    } else if (isUpper(input[i]) && left > 1 && isLower(input[i + 1]) && (i == 0 || !isUpper(input[i - 1]))) {
        cost = ReadingCost::kCapital;
    }
    return {i, 1, input.substr(i, 1), false};
}

/**
 * Gives the position from which the letters at the end of the input are the beginning of a spelling, and so may still
 * become a kana: the k of "kak", the sh of "kash".
 *
 * @param input the typed letters
 * @return the position; the length of {@code input} when there are no such letters
 */
inline size_t pendingStart(const std::string &input) {
    for (size_t length = std::min<size_t>(3, input.size()); length >= 1; length--) {
        const size_t start = input.size() - length;
        for (const auto &entry : romajiTable) {
            if (entry.first.size() > length && isLower(input[start]) && entry.first.compare(0, length, input, start) == 0) {
                return start;
            }
        }
    }
    return input.size();
}

/**
 * Tells whether an English word starts at a position and has the given length.
 *
 * A capital in the middle of capitals starts no word (NHKnews is not read from the K on).
 *
 * @param input the typed letters
 * @param i the position of the first letter
 * @param length the number of letters
 * @return true if they are a word
 */
inline bool isWordAt(const std::string &input, size_t i, size_t length) {
    if (i > 0 && isUpper(input[i]) && isUpper(input[i - 1])) {
        return false;
    }
    if (isDigit(input[i]) || (i + length < input.size() && isUpper(input[i + length - 1]) && isUpper(input[i + length]))) {
        return false;
    }
    return englishWords().contains(input.substr(i, length));
}

/**
 * Tells whether a word that follows a kana can also be read as a particle and a shorter word.
 *
 * @param input the typed letters
 * @param i the position of the first letter of the word
 * @param length the number of its letters
 * @return true if its first two letters are で, の, は, が, を, に, と, も, へ or か and the others, four or more, a word
 */
inline bool startsWithParticle(const std::string &input, size_t i, size_t length) {
    static const char *const particles[] = {"de", "no", "ha", "ga", "wo", "ni", "to", "mo", "he", "ka"};
    if (i == 0 || length < 6 || !(isVowel(input[i - 1]) || input[i - 1] == 'n')) {
        return false;
    }
    for (const char *particle : particles) {
        if (input.compare(i, 2, particle) == 0) {
            return englishWords().contains(input.substr(i + 2, length - 2));
        }
    }
    return false;
}

/**
 * Divides the typed letters into kana, letters and symbols left as they are, and English words.
 *
 * The same consonant letter twice gives っ for the first of them ("kka" gives っか). An n before a letter that is not a
 * vowel or y, or at the end of the input, gives ん. A character that is no part of a spelling in
 * {@link llmime::romajiTable} (upper case letters, digits, symbols not in the table) stays as it is, as does the comma
 * inside a number ({@link llmime::isNumberComma}).
 *
 * English words are looked for only when something in the input is no Japanese spelling: a consonant letter without its
 * vowel, a capital before a lower case letter, or a small vowel typed with l in an unusual place. The division that
 * leaves the fewest of these is taken. "printfde" gives printf and で. "made" gives まで: it has nothing to explain.
 *
 * @param input the typed letters, in ASCII
 * @param finished whether the user has finished typing it. If not, letters at the end that can still become a kana are
 *        nothing to explain: the t of "hat" may be the た of はた.
 * @return the parts in order; together they cover the whole input
 */
inline std::vector<ReadingPart> divided(const std::string &input, bool finished) {
    const size_t size = input.size();
    const size_t pending = finished ? size : pendingStart(input);
    std::vector<ReadingPart> parts;
    int cost = 0;
    for (size_t i = 0; i < size;) {
        int own = 0;
        parts.push_back(kanaPart(input, i, pending, own));
        cost += own;
        i += parts.back().length;
    }
    if (cost == 0 || englishWords().empty()) {
        return parts;
    }
    // best[i]: the lowest cost of a division of the first i letters, and its last part
    constexpr int kNone = 1 << 30;
    std::vector<int> best(size + 1, kNone);
    std::vector<ReadingPart> last(size + 1);
    best[0] = 0;
    for (size_t i = 0; i < size; i++) {
        if (best[i] == kNone) {
            continue;
        }
        int own = 0;
        ReadingPart part = kanaPart(input, i, pending, own);
        if (best[i] + own < best[i + part.length]) {
            best[i + part.length] = best[i] + own;
            last[i + part.length] = part;
        }
        const size_t longest = std::min(size - i, englishWords().longest());
        for (size_t length = EnglishWords::kShortest; length <= longest; length++) {
            if (!isWordAt(input, i, length)) {
                continue;
            }
            const size_t end = i + length;
            int word = best[i] + ReadingCost::kWord - static_cast<int>(length);
            if (end < size && isVowel(input[end]) && !isVowel(input[end - 1])) {
                word += ReadingCost::kVowelAfterWord;
            }
            if (length < 5 && isUpper(input[i])) {
                word += ReadingCost::kShortCapitalized;
            }
            if (startsWithParticle(input, i, length)) {
                word += ReadingCost::kParticleInWord;
            }
            if (word < best[end]) {
                best[end] = word;
                last[end] = {i, length, input.substr(i, length), true};
            }
        }
    }
    parts.clear();
    for (size_t end = size; end > 0; end = last[end].start) {
        parts.push_back(last[end]);
    }
    std::reverse(parts.begin(), parts.end());
    return parts;
}

/** Tells whether the character is an ASCII letter or digit. */
inline bool isLetterOrDigit(char c) {
    return isDigit(c) || isLower(c) || isUpper(c);
}

/**
 * Divides the typed letters as {@link llmime::divided} does, and leaves a full stop, a hyphen or a slash as it is typed
 * where the letters and digits on both sides stay as typed too: UTF-8, TCP/IP, example.com.
 *
 * @param input the typed letters, in ASCII
 * @param finished whether the user has finished typing it, as for {@link llmime::divided}
 * @return the parts in order; together they cover the whole input
 */
inline std::vector<ReadingPart> readingParts(const std::string &input, bool finished = false) {
    std::vector<ReadingPart> parts = divided(input, finished);
    for (size_t i = 1; i + 1 < parts.size(); i++) {
        const char symbol = input[parts[i].start];
        if (parts[i].length == 1 && (symbol == '.' || symbol == '-' || symbol == '/') &&
            isLetterOrDigit(parts[i - 1].text.back()) && isLetterOrDigit(parts[i + 1].text.front())) {
            parts[i].text = std::string(1, symbol);
        }
    }
    return parts;
}

/**
 * Converts a romaji string to hiragana, with the English words in it kept as letters ({@link llmime::readingParts}).
 *
 * @param input the typed letters, in ASCII
 * @param finished whether the user has finished typing it, as for {@link llmime::readingParts}
 * @return the reading in UTF-8; an empty string for an empty input. A letter that still waits for the rest of
 *         its kana stays as the letter: "ak" gives あk.
 */
inline std::string romajiToHiragana(const std::string &input, bool finished = false) {
    std::string result;
    for (const ReadingPart &part : readingParts(input, finished)) {
        result += part.text;
    }
    return result;
}

/**
 * Gives the bytes of the shown text that lie before each position of the romaji input.
 *
 * In "kaki" the positions 0, 2 and 4 are borders of kana; 1 (k|aki) and 3 are not. The first of two equal consonant
 * letters is a っ, which ends at its own border: in "kka" the positions 0, 1 and 3 are borders, and 2 (k|a) is not. In
 * "nn" the positions 1 and 2 both lie behind the one shown ん. Every position in an English word is a border.
 *
 * @param input the typed letters
 * @param finished whether the user has finished typing it, as for {@link llmime::readingParts}
 * @return one number per position from 0 to the length of {@code input} (so one more than its length): the number of
 *         bytes of {@link llmime::romajiToHiragana} before it; -1 where the position is not on the border of a kana
 */
inline std::vector<int> shownBytesAt(const std::string &input, bool finished = false) {
    std::vector<int> bytes(input.size() + 1, -1);
    bytes[0] = 0;
    int shown = 0;
    for (const ReadingPart &part : readingParts(input, finished)) {
        const int end = shown + static_cast<int>(part.text.size());
        for (size_t k = 1; k < part.length; k++) {
            if (part.word) {
                bytes[part.start + k] = shown + static_cast<int>(k);
            } else if (part.text == "ん") {
                bytes[part.start + k] = end;
            }
        }
        bytes[part.start + part.length] = end;
        shown = end;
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
 * Tells whether kana can follow an English word in its bunsetsu: nothing, a particle, a form of する or だ, or a symbol.
 *
 * @param kana the reading after the word
 * @return true if it starts with one of them
 */
inline bool canFollowWord(const std::string &kana) {
    static const char *const starts[] = {"は", "が", "を", "に", "で", "と", "も", "の", "へ", "や", "から", "まで",
                                         "より", "だけ", "だ", "など", "なら", "する", "すれ", "した", "して", "しな",
                                         "しま", "され", "させ", "っぽ", "、", "。", "「", "」", "（", "）", "？", "！"};
    return kana.empty() || std::any_of(std::begin(starts), std::end(starts),
                                       [&](const char *start) { return kana.rfind(start, 0) == 0; });
}

/**
 * Gives the candidate with an English word for a bunsetsu whose letters are all kana: "makewo" shows まけを, and the
 * candidate is makeを.
 *
 * @param input the typed letters of the whole reading, finished
 * @param from the byte offset of the bunsetsu in {@link llmime::romajiToHiragana} of {@code input}
 * @param to the byte offset of its end
 * @return the longest word of four letters or more that starts the bunsetsu and ends at the border of a kana in it, then
 *         the other kana of the bunsetsu; empty when there is none, when the other kana do not follow a word
 *         ({@link llmime::canFollowWord}), or when the bunsetsu has a word kept as letters
 */
inline std::string englishCandidate(const std::string &input, size_t from, size_t to) {
    constexpr size_t kShortest = 4;
    std::string found;
    std::string word;
    std::string rest;
    size_t shown = 0;
    bool inside = false;
    size_t start = 0;
    for (const ReadingPart &part : readingParts(input, true)) {
        if (shown == from) {
            inside = true;
            start = part.start;
        }
        shown += part.text.size();
        if (!inside) {
            continue;
        }
        if (shown > to || part.word) {
            return "";
        }
        rest += part.text;
        word = input.substr(start, part.start + part.length - start);
        if (word.size() >= kShortest && englishWords().contains(word)) {
            found = word;
            rest.clear();
        }
        if (shown == to) {
            return found.empty() || !canFollowWord(rest) ? "" : found + rest;
        }
    }
    return "";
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
