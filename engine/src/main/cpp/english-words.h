#pragma once
/**
 * @file
 * The English words that stay letters in a Japanese reading. Kept apart from the engine so that it can be tested
 * without fcitx5 (src/test/cpp/romaji-test.cpp).
 */

#include <algorithm>
#include <fstream>
#include <string>
#include <unordered_set>

namespace llmime {

/** A set of English words, read from files of one word a line. */
class EnglishWords {
    /** The words as the files give them. */
    std::unordered_set<std::string> words_;
    /** The length of the longest word. */
    size_t longest_ = 0;

    /** Tells whether the character is an upper case ASCII letter. */
    static bool isUpper(char c) { return c >= 'A' && c <= 'Z'; }

public:
    /** The fewest letters of a word: shorter ones are too often a part of a Japanese reading. */
    static constexpr size_t kShortest = 3;

    /**
     * Adds a word.
     *
     * @param word the word, in ASCII; one shorter than {@code kShortest} is left out
     */
    void add(const std::string &word) {
        if (word.size() >= kShortest) {
            words_.insert(word);
            longest_ = std::max(longest_, word.size());
        }
    }

    /**
     * Adds the words of a file. Empty lines and lines that start with # are left out.
     *
     * @param path the path of the file
     * @return false when the file cannot be read; the words are then as before
     */
    bool load(const std::string &path) {
        std::ifstream in(path);
        if (!in) {
            return false;
        }
        std::string line;
        while (std::getline(in, line)) {
            if (!line.empty() && line[0] != '#') {
                add(line);
            }
        }
        return true;
    }

    /** Returns whether there is no word. */
    bool empty() const { return words_.empty(); }

    /** Returns the length of the longest word. */
    size_t longest() const { return longest_; }

    /**
     * Tells whether typed letters are a word: one of the list as it is, or a lower case word of the list with its first
     * letter or all of its letters in upper case.
     *
     * @param typed the letters as typed
     * @return true if they are a word
     */
    bool contains(const std::string &typed) const {
        if (words_.count(typed) != 0) {
            return true;
        }
        if (typed.size() < kShortest || !isUpper(typed[0])) {
            return false;
        }
        const size_t upper = static_cast<size_t>(std::count_if(typed.begin(), typed.end(), isUpper));
        if (upper != 1 && upper != typed.size()) {
            return false;
        }
        std::string lower = typed;
        for (char &c : lower) {
            if (isUpper(c)) {
                c = static_cast<char>(c + ('a' - 'A'));
            }
        }
        return words_.count(lower) != 0;
    }
};

/**
 * Returns the words the readings are made with. It is empty until the engine loads them, and a reading is then made
 * without looking for words.
 *
 * @return the words of this process; they are changed only before the first reading
 */
inline EnglishWords &englishWords() {
    static EnglishWords words;
    return words;
}
} // namespace llmime
