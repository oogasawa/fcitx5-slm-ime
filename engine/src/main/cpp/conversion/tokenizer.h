#pragma once
/**
 * @file
 * The character vocabulary of the model: tokenizer.json, a JSON object from character to id. The ids 0 to 4 are
 * [PAD], [BOS], [EOS], [UNK] and [SEP].
 */
#include <string>
#include <unordered_map>
#include <vector>

namespace llmime::conversion {

/**
 * Maps characters to the ids of the model and back.
 *
 * Used by {@code Converter} to turn the source text into the ids the model reads and the model's ids into text. The
 * vocabulary is read once by the constructor and not changed after, so any thread may call the methods.
 */
class Tokenizer {
public:
    /** The id of [UNK], for a character outside the vocabulary. It is the id the model was trained with. */
    static constexpr int kUnk = 3;
    /** The id of [SEP], which stands between the parts of the source. It is the id the model was trained with. */
    static constexpr int kSep = 4;
    /** The first id that stands for a character; the ids below it are the special tokens [PAD] to [SEP]. */
    static constexpr int kFirstCharacter = 5;
private:
    /** The id of every character of the vocabulary. */
    std::unordered_map<char32_t, int> charToId_;
    /** The character of every id up to the largest one; 0 for an id that is no character (a special token or a gap). */
    std::vector<char32_t> idToChar_;
public:

    /**
     * Reads the vocabulary.
     *
     * Entries whose id is negative or below {@code kFirstCharacter}, and entries whose key is not exactly one
     * character, are left out.
     *
     * @param path the tokenizer.json file
     * @throws std::runtime_error if the file cannot be opened, or an id is {@code 1 << 24} or more
     * @throws nlohmann::json::exception if the file is not a JSON object whose values are integers
     */
    explicit Tokenizer(const std::string &path);
    /**
     * Turns ids into text.
     *
     * @param ids the ids the model wrote; may be empty
     * @return the characters of the ids in order. The special tokens, and the ids that are out of range or have no
     *         character, are skipped.
     */
    std::u32string decode(const std::vector<int> &ids) const;

    /**
     * Turns text into ids.
     *
     * @param text the text; may be empty
     * @return one id per character; a character outside the vocabulary is {@code kUnk}
     */
    std::vector<int> encode(const std::u32string &text) const;

    /**
     * Returns the id of a character.
     *
     * @param c a code point
     * @return its id, or {@code kUnk} when it is not in the vocabulary
     */
    int idOf(char32_t c) const;
    /**
     * Returns the number of ids, which is one more than the largest id of the file (special tokens included).
     *
     * @return the number of ids; 0 when the file holds none
     */
    size_t size() const { return idToChar_.size(); }
};
} // namespace llmime::conversion
