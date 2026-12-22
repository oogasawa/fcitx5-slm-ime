// The user dictionary file (~/.local/share/slm-ime/user_dictionary.tsv) and the hard-word table it is filled from,
// without any GUI: the editing window (slm-ime-dictionary) and its tests use this.
// A line is: reading TAB word [TAB kind [TAB field]]. Empty lines and lines starting with '#' are
// not entries: reading them leaves them out, so writing the table back drops them.
#pragma once

#include <filesystem>
#include <string>
#include <vector>

namespace llmime {

/// One line of a dictionary table.
struct DictionaryEntry {
    std::string reading;
    std::string word;
    std::string kind;   ///< "yoji", "rare" or empty
    std::string field;  ///< medicine, law, ... or empty

    /// Whether all four columns are equal.
    bool operator==(const DictionaryEntry &o) const {
        return reading == o.reading && word == o.word && kind == o.kind && field == o.field;
    }
};

/// Reads a table. A missing file gives an empty list; lines without a reading and a word are skipped.
std::vector<DictionaryEntry> readDictionary(const std::filesystem::path &path);

/// Writes a table to a temporary file next to `path` and renames it over `path`, so that the engine never reads
/// half a file. A TAB or a line end in a cell becomes a space, and the file (and the directory, when made here) is
/// for the user only. Creates the directory. Throws std::runtime_error on failure.
void writeDictionary(const std::filesystem::path &path, const std::vector<DictionaryEntry> &entries);

/// Adds the entries of `chosen` that `into` does not hold yet (the same reading and word); returns how many.
size_t addMissing(std::vector<DictionaryEntry> &into, const std::vector<DictionaryEntry> &chosen);

/// The entries whose field equals `field` (when not empty) and whose reading starts with `readingPrefix` (when not empty).
std::vector<DictionaryEntry> filterDictionary(const std::vector<DictionaryEntry> &all, const std::string &field,
                                              const std::string &readingPrefix);

/// The distinct non-empty fields of `all`, sorted.
std::vector<std::string> fieldsOf(const std::vector<DictionaryEntry> &all);

/// $XDG_DATA_HOME/slm-ime/user_dictionary.tsv (or ~/.local/share/...); the place the engine reads, unless it is
/// pointed to another file with SLM_IME_HINTS.
std::filesystem::path userDictionaryPath();

/// The distributed table: $SLM_IME_HARD_WORDS or /usr/share/slm-ime/model/hard_words.tsv.
std::filesystem::path hardWordsPath();

}  // namespace llmime
