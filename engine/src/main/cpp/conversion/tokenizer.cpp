#include "conversion/tokenizer.h"

#include "conversion/text.h"

#include <nlohmann/json.hpp>

#include <fstream>
#include <stdexcept>

namespace llmime::conversion {

namespace {
/**
 * The largest id the constructor accepts, exclusive: a file with an id of this size or more is rejected as damaged.
 * The table from id to character at this limit would be about 64 MB (4 bytes for each of 2^24 ids), far larger than
 * the real one. It keeps a damaged file from making the table grow without a bound; a larger value allows a larger
 * vocabulary and a larger allowed table.
 * Chosen by hand; no measurement is recorded.
 */
constexpr int kLargestId = 1 << 24;
} // namespace

Tokenizer::Tokenizer(const std::string &path) {
    std::ifstream in(path);
    if (!in) {
        throw std::runtime_error("cannot read the tokenizer " + path);
    }
    auto vocab = nlohmann::json::parse(in);
    for (const auto &[key, value] : vocab.items()) {
        int id = value.get<int>();
        if (id < 0) {
            continue;
        }
        if (id >= kLargestId) {
            throw std::runtime_error("the tokenizer has an id out of range: " + path);
        }
        if (static_cast<size_t>(id) >= idToChar_.size()) {
            idToChar_.resize(static_cast<size_t>(id) + 1, 0);
        }
        if (id < kFirstCharacter) {
            continue;  // the special tokens are not characters
        }
        std::u32string chars = toU32(key);
        if (chars.size() == 1) {
            charToId_[chars[0]] = id;
            idToChar_[static_cast<size_t>(id)] = chars[0];
        }
    }
}

std::u32string Tokenizer::decode(const std::vector<int> &ids) const {
    std::u32string text;
    for (int id : ids) {
        if (id >= kFirstCharacter && static_cast<size_t>(id) < idToChar_.size() && idToChar_[id] != 0) {
            text.push_back(idToChar_[static_cast<size_t>(id)]);
        }
    }
    return text;
}

int Tokenizer::idOf(char32_t c) const {
    auto it = charToId_.find(c);
    return it == charToId_.end() ? kUnk : it->second;
}

std::vector<int> Tokenizer::encode(const std::u32string &text) const {
    std::vector<int> ids;
    ids.reserve(text.size());
    for (char32_t c : text) {
        ids.push_back(idOf(c));
    }
    return ids;
}
} // namespace llmime::conversion
