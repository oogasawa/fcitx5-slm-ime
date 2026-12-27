// The user dictionary file (~/.local/share/slm-ime/user_dictionary.tsv), without any GUI: the editing window
// (slm-ime-dictionary) and its tests use this.
// A line is: reading TAB word [TAB kind [TAB field]]. Empty lines, lines starting with '#' (comments) and lines
// without a reading and a word are not entries (the engine skips them too). Reading hands the lines that are no entry
// and not empty back, and writing puts them in front of the entries, so that saving loses none of them.
#pragma once

#include <filesystem>
#include <string>
#include <vector>

namespace llmime {

/// One line of a dictionary table.
struct DictionaryEntry {
    std::string reading;
    std::string word;
    std::string kind;   ///< what the word is (term, person, ...) or empty
    std::string field;  ///< medicine, law, ... or empty

    /// Whether all four columns are equal.
    bool operator==(const DictionaryEntry &o) const {
        return reading == o.reading && word == o.word && kind == o.kind && field == o.field;
    }
};

/// Reads a table. A missing file gives an empty list. Throws std::runtime_error when the path exists and cannot be read
/// (no permission, a directory). The lines that are no entry and not empty, unchanged, are put in `others` when it
/// is not null.
std::vector<DictionaryEntry> readDictionary(const std::filesystem::path &path,
                                            std::vector<std::string> *others = nullptr);

/// $XDG_DATA_HOME/slm-ime/user_dictionary.tsv (or ~/.local/share/...); the place the engine reads, unless it is
/// pointed to another file with SLM_IME_HINTS.
std::filesystem::path userDictionaryPath();

/// Writes a table to a temporary file next to `path` and renames it over `path`, so that the engine never reads
/// half a file. A TAB or a line end in a cell becomes a space, and the file (and the directory, when made here) is
/// for the user only. The lines of `others` (what readDictionary left out) come first. Creates the directory. Throws
/// std::runtime_error on failure.
void writeDictionary(const std::filesystem::path &path, const std::vector<DictionaryEntry> &entries,
                     const std::vector<std::string> &others = {});
}  // namespace llmime
