#pragma once
// The character vocabulary of the model: tokenizer.json, a JSON object from character to id. The ids 0 to 4 are
// [PAD], [BOS], [EOS], [UNK] and [SEP].
#include <string>
#include <unordered_map>
#include <vector>

namespace llmime::conversion {

// Maps characters to the ids of the model and back.
class Tokenizer {
public:
    // Id of [UNK], for a character outside the vocabulary.
    static constexpr int kUnk = 3;

    // Id of [SEP].
    static constexpr int kSep = 4;

    // The first id that stands for a character.
    static constexpr int kFirstCharacter = 5;
private:
    std::unordered_map<char32_t, int> charToId_;

    std::vector<char32_t> idToChar_;
public:

    // Throws std::runtime_error when the file cannot be read.
    explicit Tokenizer(const std::string &path);

    // The characters of the ids, without the special tokens.
    std::u32string decode(const std::vector<int> &ids) const;

    // One id per character; a character outside the vocabulary is [UNK].
    std::vector<int> encode(const std::u32string &text) const;

    // The id of the character `c`, or kUnk when it is not in the vocabulary.
    int idOf(char32_t c) const;

    // The number of ids, which is one more than the largest id of the file (special tokens included).
    size_t size() const { return idToChar_.size(); }
};
} // namespace llmime::conversion
