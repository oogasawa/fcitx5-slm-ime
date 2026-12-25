#pragma once
/**
 * @file
 * The words of a dictionary that a typed reading may hold, which a model trained with hints
 * (data-processing/src/main/python/prep/add_hints.py) reads in front of its source as "reading=word reading=word ...
 * SEP", and copies where they fit. The words are those whose reading is a stretch of the typed reading at least
 * {@code shortest} kana long and that are at least {@code fewestChars} characters long, the longest readings first, at
 * most {@code most} of them: the rules of add_hints.py, so that the model gets the form it was trained on. The words it
 * could not copy are put in by {@code substituteHints}.
 *
 * A {@code DictionaryHints} is read once and not changed after, so that any thread may use it ({@code HintTable} swaps
 * in a new one).
 */
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace llmime::conversion {

/**
 * The two conditions a word of the user dictionary has to meet to be given to the model as a hint, the limits that the
 * engine of version 2.5 applies. They are counted in characters (code points: the strings are {@code std::u32string}),
 * not in bytes. The engine ({@code DictionaryHints}) and the window of slm-ime-dictionary both take them from here, so
 * a change is made in this one place.
 *
 * The reading of a hint is at least this many kana long. The standard model was trained with hints of 5 kana or more,
 * the extended model with hints of 6 kana or more. A smaller value gives hints for shorter readings, which neither
 * model was trained with.
 */
inline constexpr size_t kShortestReading = 5;
/**
 * The word of a hint is at least this many characters long. It is the value of {@code --fewest-chars} in
 * add_hints.py, the rule the model was trained with.
 */
inline constexpr size_t kFewestWordChars = 3;
/**
 * How many words of the table one reading is given at most. strategy2-v4 was trained with 4; plan 070 measured 10 as
 * not lower than 4 on Wikipedia and FineWeb-2. A larger value gives the model more hints and makes the source longer.
 */
inline constexpr size_t kMostHints = 10;

/**
 * Tells whether a word with this reading is given to the model as a hint: its reading is at least
 * {@code kShortestReading} kana long and the word is at least {@code kFewestWordChars} characters long (the rule
 * {@code DictionaryHints} applies with its default limits).
 *
 * @param reading the reading of the word, in characters
 * @param word the word, in characters
 * @return true when both conditions hold
 */
inline bool givenAsHint(const std::u32string &reading, const std::u32string &word) {
    return reading.size() >= kShortestReading && word.size() >= kFewestWordChars;
}

/** A word of the dictionary, which the model copies. */
struct Hint {
    /** The reading of the word, in hiragana. */
    std::u32string reading;
    /** The word as it is written. */
    std::u32string word;
};

/**
 * The words of a dictionary file that can be hints, found by the stretches of a typed reading.
 *
 * {@code HintTable} holds one and swaps it for a new one when the file is read again. Nothing changes after the
 * constructor, so any thread may call the methods.
 */
class DictionaryHints {
    /** The words of each reading, in the order of the file. */
    std::unordered_map<std::u32string, std::vector<std::u32string>> words_;
    /** The lengths of the readings in {@code words_} (at least {@code shortest} long), the longest first. */
    std::vector<size_t> lengths_;
    /** How many hints {@code of} returns at most. */
    size_t most_ = kMostHints;
    /** How many words are kept. */
    size_t count_ = 0;
public:
    /** Makes a table without words: no hints. */
    DictionaryHints() = default;
    /**
     * Reads a table of "reading TAB word [TAB kind [TAB field]]" lines
     * (data-processing/src/main/python/prep/hard_words.py), keeping the words of at least {@code fewestChars}
     * characters in the order of the file; the words of a reading shorter than {@code shortest} are not kept, as they
     * can never be found. A CR before the line end is ignored, and so is a line that starts with "#" (a TAB before the
     * "#" makes the line a word whose reading starts with "#"). A line without a TAB is ignored. The time and the
     * memory grow with the size of the file. The defaults are the limits of the constants above.
     *
     * @param path the table file
     * @param shortest the fewest characters of a reading that is kept
     * @param fewestChars the fewest characters of a word that is kept
     * @param most how many hints {@code of} returns at most; 0 gives no hints at all
     * @throws std::runtime_error if the file cannot be opened or is not a regular file
     */
    explicit DictionaryHints(const std::string &path, size_t shortest = kShortestReading,
                             size_t fewestChars = kFewestWordChars, size_t most = kMostHints);

    /**
     * Tells whether the table holds no word.
     *
     * @return true when no word was kept
     */
    bool empty() const { return words_.empty(); }
    /**
     * Returns the words whose readings are stretches of the reading, the longest readings first, and for equal
     * lengths from the left; the words of one reading are in the order of the file. A word that is already in the
     * result (under any reading) is not added again. The time grows with the number of distinct reading lengths
     * times the length of the reading.
     *
     * @param reading the hiragana the user typed; may be empty
     * @return at most {@code most} hints; empty when {@code most} is 0 or nothing matches
     */
    std::vector<Hint> of(const std::u32string &reading) const;
    /**
     * Returns how many words the table holds (those that can be hints).
     *
     * @return the number of kept words, counted with their duplicates
     */
    size_t size() const { return count_; }
};

/**
 * The table of the user dictionary ($XDG_DATA_HOME/slm-ime/user_dictionary.tsv), which can be read again while the
 * conversions run on other threads: reload() makes a new {@code DictionaryHints} and swaps it in, and a conversion
 * that has taken the old one goes on with it. A file that does not exist gives a table without words.
 *
 * {@code Converter} owns one. Every method may be called from any thread; a mutex guards the pointer to the table and
 * the text of the problem.
 */
class HintTable {
    /** The table file; empty for no file. */
    std::string path_;
    /** How many hints one reading is given at most. */
    size_t most_;
    /** Guards {@code problem_} and {@code table_}. */
    mutable std::mutex mutex_;
    /** Why the file could not be read; empty when it could, or when there is no file. Guarded by {@code mutex_}. */
    std::string problem_;
    /** The table in use; replaced as a whole by {@code reload}. Guarded by {@code mutex_}. */
    std::shared_ptr<const DictionaryHints> table_;
public:
    /**
     * Reads the file. When it exists and cannot be read (a directory, no permission) the table has no words and
     * {@code problem()} says why; no exception is thrown.
     *
     * @param path the table file; empty: no words; a file that does not exist: no words
     * @param most how many words of the table a reading is given at most; 0: none
     */
    explicit HintTable(std::string path = "", size_t most = kMostHints);
    /**
     * Returns the words whose readings are stretches of the reading ({@code DictionaryHints::of}), by the table at
     * this moment.
     *
     * @param reading the hiragana the user typed; may be empty
     * @return the hints, as {@code DictionaryHints::of} returns them
     */
    std::vector<Hint> of(const std::u32string &reading) const;
    /**
     * Returns why the table has no words although the file exists (it could not be read).
     *
     * @return the message of the error of the last read at construction; empty when there is no problem. A failed
     *         {@code reload} does not change it; a successful one clears it.
     */
    std::string problem() const;
    /**
     * Reads the file again and swaps in the new table. When the file cannot be read the old table stays. A file that
     * does not exist gives a table without words.
     *
     * @return the number of words of the new table
     * @throws std::runtime_error if the file exists and cannot be read
     */
    size_t reload();
    /**
     * Returns how many words the table at this moment holds.
     *
     * @return the number of kept words
     */
    size_t size() const;
private:
    /**
     * Returns the table in use now, taken under the lock.
     *
     * @return the current table; never null
     */
    std::shared_ptr<const DictionaryHints> current() const;
    /**
     * Reads the table from the file now.
     *
     * @return the new table; without words when there is no file
     * @throws std::runtime_error if the file exists and cannot be read
     */
    std::shared_ptr<const DictionaryHints> read() const;
};

/**
 * Returns the hints that {@code hintedSource} writes into the source for this reading: as many of {@code hints}, from
 * the first, as fit in {@code maxLen} together with the reading. The text before the cursor gets the room that is left.
 *
 * @param reading the hiragana the user typed
 * @param hints the candidate hints, from {@code DictionaryHints::of}
 * @param maxLen the most characters of the source, in characters
 * @return the first hints of {@code hints} whose text, SEP, one more SEP and the reading fit in {@code maxLen}; empty
 *         when not even the first one fits
 */
std::vector<Hint> hintsRead(const std::u32string &reading, std::vector<Hint> hints, size_t maxLen);

/**
 * Returns the source of a model trained with hints, as text, with U+001F where the tokenizer is to put SEP:
 * "reading=word ... SEP &lt;text before the cursor&gt; SEP &lt;reading&gt;", the text before the cursor cut to its last
 * {@code contextChars} characters and then from the left so that the source stays within {@code maxLen} characters.
 * Only the hints of {@code hintsRead} are written. Without any, the source is "&lt;text before the cursor&gt; SEP
 * &lt;reading&gt;". The reading is never cut, so the result is longer than {@code maxLen} when the reading alone is.
 *
 * @param context the text before the cursor; may be empty
 * @param reading the hiragana the user typed
 * @param contextChars how many characters of the end of {@code context} are used at most
 * @param hints the hints for the reading, from {@code DictionaryHints::of}; may be empty
 * @param maxLen the most characters of the source
 * @return the source text, with U+001F for SEP
 */
std::u32string hintedSource(const std::u32string &context, const std::u32string &reading, size_t contextChars,
                            const std::vector<Hint> &hints, size_t maxLen);
} // namespace llmime::conversion
