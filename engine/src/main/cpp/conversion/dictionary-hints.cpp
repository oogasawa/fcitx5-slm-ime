#include "conversion/dictionary-hints.h"

#include "conversion/text.h"

#include <algorithm>
#include <filesystem>
#include <fstream>
#include <set>
#include <stdexcept>

namespace llmime::conversion {

namespace {

/**
 * Makes the text that goes in front of the source: "reading=word reading=word ..." and SEP (U+001F).
 *
 * @param hints the hints to write; may be empty, which gives SEP alone
 * @return the text of the hints, separated by a space, ended by SEP
 */
std::u32string headOf(const std::vector<Hint> &hints) {
    std::u32string head;
    for (const auto &h : hints) {
        head += (head.empty() ? U"" : U" ") + h.reading + U'=' + h.word;
    }
    head += U'\x1f';
    return head;
}

/**
 * Returns the last characters of a text.
 *
 * @param text the text
 * @param room how many characters at most; 0 gives an empty text
 * @return the last {@code room} characters of {@code text}, or all of it when it is not longer
 */
std::u32string lastChars(const std::u32string &text, size_t room) {
    return text.size() > room ? text.substr(text.size() - room) : text;
}
} // namespace

std::vector<Hint> hintsRead(const std::u32string &reading, std::vector<Hint> hints, size_t maxLen) {
    // From the end, where the words with the shortest readings are
    while (!hints.empty() && headOf(hints).size() + 1 + reading.size() > maxLen) {
        hints.pop_back();
    }
    return hints;
}

std::u32string hintedSource(const std::u32string &context, const std::u32string &reading, size_t contextChars,
                            const std::vector<Hint> &hints, size_t maxLen) {
    const std::vector<Hint> read = hintsRead(reading, hints, maxLen);
    const char32_t sep = U'\x1f';
    std::u32string before = lastChars(context, contextChars);
    // Without hints the source is the text before the cursor, SEP and the reading, the text cut from the left so that
    // the source fits the positions of the model
    auto plain = [&] {
        size_t room = maxLen > reading.size() + 1 ? maxLen - reading.size() - 1 : 0;
        return lastChars(before, room) + sep + reading;
    };
    if (read.empty()) {
        return plain();
    }
    const std::u32string head = headOf(read);
    return head + lastChars(before, maxLen - head.size() - 1 - reading.size()) + sep + reading;
}

DictionaryHints::DictionaryHints(const std::string &path, size_t shortest, size_t fewestChars, size_t most)
    : most_(most) {
    std::ifstream in(path);
    if (!in || !std::filesystem::is_regular_file(path)) {
        throw std::runtime_error("cannot read the dictionary of hints " + path);
    }
    std::set<size_t, std::greater<>> lengths;
    std::string line;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        // A TAB before a "#" marks a word whose reading starts with "#", which the window writes so
        const bool marked = line.compare(0, 2, "\t#") == 0;
        if (marked) {
            line.erase(0, 1);
        }
        size_t tab = line.find('\t');
        // A "#" line is a comment, as the window of slm-ime-dictionary reads the file
        if (tab == std::string::npos || (line[0] == '#' && !marked)) {
            continue;
        }
        size_t end = line.find('\t', tab + 1);
        std::u32string reading = toU32(line.substr(0, tab));
        std::u32string word = toU32(line.substr(tab + 1, end == std::string::npos ? std::string::npos : end - tab - 1));
        if (word.size() < fewestChars || reading.size() < shortest) {
            continue;
        }
        words_[reading].push_back(word);
        count_++;
        lengths.insert(reading.size());
    }
    lengths_.assign(lengths.begin(), lengths.end());
}

std::vector<Hint> DictionaryHints::of(const std::u32string &reading) const {
    std::vector<Hint> found;
    if (most_ == 0) {
        return found;
    }
    for (size_t n : lengths_) {
        for (size_t i = 0; i + n <= reading.size(); i++) {
            std::u32string stretch = reading.substr(i, n);
            auto it = words_.find(stretch);
            if (it == words_.end()) {
                continue;
            }
            for (const auto &word : it->second) {
                bool seen = std::any_of(found.begin(), found.end(), [&](const Hint &h) { return h.word == word; });
                if (!seen) {
                    found.push_back({stretch, word});
                    if (found.size() == most_) {
                        return found;
                    }
                }
            }
        }
    }
    return found;
}
} // namespace llmime::conversion

namespace llmime::conversion {

HintTable::HintTable(std::string path, size_t most)
    : path_(std::move(path)), most_(most), table_(std::make_shared<const DictionaryHints>()) {
    try {
        table_ = read();
    } catch (const std::exception &e) {
        // The file exists but cannot be read: no hints, and the owner of the table can tell why
        problem_ = e.what();
    }
}

std::shared_ptr<const DictionaryHints> HintTable::current() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return table_;
}

std::vector<Hint> HintTable::of(const std::u32string &reading) const { return current()->of(reading); }

std::string HintTable::problem() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return problem_;
}

std::shared_ptr<const DictionaryHints> HintTable::read() const {
    std::error_code ignored;
    if (path_.empty() || !std::filesystem::exists(path_, ignored)) {
        return std::make_shared<const DictionaryHints>();
    }
    return std::make_shared<const DictionaryHints>(path_, kShortestReading, kFewestWordChars, most_);
}

size_t HintTable::size() const { return current()->size(); }

size_t HintTable::reload() {
    std::shared_ptr<const DictionaryHints> fresh = read();
    {
        std::lock_guard<std::mutex> lock(mutex_);
        table_ = fresh;
        problem_.clear();
    }
    return fresh->size();
}
} // namespace llmime::conversion
