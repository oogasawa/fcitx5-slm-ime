#pragma once
// The words of a dictionary that a typed reading may hold, which a model trained with hints
// (data-processing/src/main/python/prep/add_hints.py) reads in front of its source as "reading=word reading=word ...
// SEP", and copies where they fit. The words are those whose reading is a stretch of the typed reading at least
// `shortest` kana long and that are at least `fewestChars` characters long, the longest readings first, at most `most`
// of them: the rules of add_hints.py, so that the model gets the form it was trained on. The words it could not copy
// are put in by HintSubstitution.
//
// A DictionaryHints is read once and not changed after, so that any thread may use it (HintTable swaps in a new one).
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace llmime::conversion {

// The two conditions a word of the user dictionary has to meet to be given to the model as a hint, the limits that the
// engine of version 2.5 applies (the model of version 2.5 was trained with a reading of at least 5 kana). They are counted
// in characters (code points: the strings are std::u32string), not in bytes. The engine (DictionaryHints) and the
// window of slm-ime-dictionary both take them from here, so a change is made in this one place.
// The reading of a hint is at least this many kana long.
inline constexpr size_t kShortestReading = 5;
// The word of a hint is at least this many characters long.
inline constexpr size_t kFewestWordChars = 3;
// How many words of the table one reading is given at most. strategy2-v4 was trained with 4; plan 070 measured 10 as
// not lower than 4 on Wikipedia and FineWeb-2.
inline constexpr size_t kMostHints = 10;

// True when a word with this reading is given to the model as a hint: its reading is at least kShortestReading kana long
// and the word is at least kFewestWordChars characters long (the rule DictionaryHints applies with its default limits).
inline bool givenAsHint(const std::u32string &reading, const std::u32string &word) {
    return reading.size() >= kShortestReading && word.size() >= kFewestWordChars;
}

// A word of the dictionary, which the model copies.
struct Hint {
    std::u32string reading;
    std::u32string word;
};

// The words of a dictionary file that can be hints, found by the stretches of a typed reading.
class DictionaryHints {
    std::unordered_map<std::u32string, std::vector<std::u32string>> words_;
    std::vector<size_t> lengths_; // of the readings at least `shortest` long, the longest first
    size_t most_ = kMostHints;
    size_t count_ = 0;
public:
    // No words: no hints.
    DictionaryHints() = default;
    // Reads a table of "reading TAB word [TAB kind [TAB field]]" lines
    // (data-processing/src/main/python/prep/hard_words.py), keeping the words of at least `fewestChars` characters in
    // the order of the file; the words of a reading shorter than `shortest` are not kept, as they can never be found.
    // A CR before the line end is ignored, and so is a line that starts with "#" (a TAB before the "#" makes the line
    // a word whose reading starts with "#"). `most` 0 gives no hints at all.
    // Throws std::runtime_error when it cannot be read (it is no file that can be opened). The defaults are the
    // limits of the constants above.
    explicit DictionaryHints(const std::string &path, size_t shortest = kShortestReading,
                             size_t fewestChars = kFewestWordChars, size_t most = kMostHints);

    // Whether the table holds no word.
    bool empty() const { return words_.empty(); }
    // The words whose readings are stretches of the reading, the longest readings first.
    std::vector<Hint> of(const std::u32string &reading) const;
    // How many words the table holds (those that can be hints).
    size_t size() const { return count_; }
};

// The table of the user dictionary ($XDG_DATA_HOME/slm-ime/user_dictionary.tsv), which can be read again while the
// conversions run on other threads: reload() makes a new DictionaryHints and swaps it in, and a conversion that has
// taken the old one goes on with it. A file that does not exist gives a table without words.
class HintTable {
    std::string path_;
    size_t most_;
    mutable std::mutex mutex_;
    std::string problem_; // guarded by mutex_
    std::shared_ptr<const DictionaryHints> table_;
public:
    // Reads `path` (empty: no words); a reading is given at most `most` words of it (0: none). When the file exists
    // and cannot be read (a directory, no permission) the table has no words and problem() says why.
    explicit HintTable(std::string path = "", size_t most = kMostHints);
    // The words whose readings are stretches of the reading (DictionaryHints::of), by the table at this moment.
    std::vector<Hint> of(const std::u32string &reading) const;
    // Why the table has no words although the file exists (it could not be read): empty when there is no problem.
    std::string problem() const;
    // Reads the file again and returns the number of its words. When it cannot be read the old table stays and
    // std::runtime_error is thrown. Any thread, at any time.
    size_t reload();
    // How many words the table at this moment holds.
    size_t size() const;
private:
    // The table in use now.
    std::shared_ptr<const DictionaryHints> current() const;
    // The table read from the file now (without words when there is no file).
    std::shared_ptr<const DictionaryHints> read() const;
};

// The hints that hintedSource writes into the source for this reading: all of `hints`, or none when they and the
// reading alone are longer than `maxLen`.
std::vector<Hint> hintsRead(const std::u32string &reading, std::vector<Hint> hints, size_t maxLen);

// The source of a model trained with hints, as text, with U+001F where the tokenizer is to put SEP:
// "reading=word ... SEP <text before the cursor> SEP <reading>", the text before the cursor cut to its last
// `contextChars` characters and then from the left so that the source stays within `maxLen` characters. Without
// hints, or when the hints and the reading alone are too long, "<text before the cursor> SEP <reading>".
std::u32string hintedSource(const std::u32string &context, const std::u32string &reading, size_t contextChars,
                            const std::vector<Hint> &hints, size_t maxLen);
} // namespace llmime::conversion
