/**
 * @file
 * The user dictionary file (~/.local/share/slm-ime/user_dictionary.tsv) and the hard-word table it is filled from,
 * without any GUI: the editing window (slm-ime-dictionary) and its tests use this.
 * A line is: reading TAB word [TAB kind [TAB field]]. Empty lines, lines starting with '#' (comments) and lines
 * without a reading and a word are not entries (the engine skips them too); a word whose reading starts with '#' is
 * written with a TAB before it, which makes it no comment. Reading hands the lines that are no entry
 * and not empty back, and writing puts them in front of the entries, so that saving loses none of them.
 *
 * The functions keep no state and may be called from any thread; two threads or processes that write the same file
 * at the same time are not coordinated, and the last rename wins.
 */
#pragma once

#include <filesystem>
#include <string>
#include <vector>

namespace llmime {

/**
 * One line of a dictionary table.
 */
struct DictionaryEntry {
    /** The reading of the word, in kana; not empty in an entry that was read from a file. */
    std::string reading;
    /** The word the reading is converted to; not empty in an entry that was read from a file. */
    std::string word;
    /** The kind of the word: "yoji", "rare" or empty. */
    std::string kind;
    /** The field of the word: medicine, law, ... or empty. */
    std::string field;

    /**
     * Tells whether all four columns are equal.
     *
     * @param o the entry to compare with
     * @return true if reading, word, kind and field are all equal
     */
    bool operator==(const DictionaryEntry &o) const {
        return reading == o.reading && word == o.word && kind == o.kind && field == o.field;
    }
};

/**
 * Adds the entries that a list does not hold yet.
 *
 * Two entries are the same when the reading and the word are the same, whatever the kind and the field; an entry that
 * occurs twice in {@code chosen} is added once. The entries are added at the end, in the order of {@code chosen}.
 *
 * @param into the list to add to, changed in place
 * @param chosen the entries to add
 * @return the number of entries added
 */
size_t addMissing(std::vector<DictionaryEntry> &into, const std::vector<DictionaryEntry> &chosen);

/**
 * Collects the fields of a list.
 *
 * @param all the entries
 * @return the distinct non-empty fields of {@code all}, sorted
 */
std::vector<std::string> fieldsOf(const std::vector<DictionaryEntry> &all);

/**
 * Selects the entries of a list by field and by the start of the reading.
 *
 * @param all the entries
 * @param field the field the entries must have; empty selects every field
 * @param readingPrefix the start the reading must have, compared byte by byte; empty selects every reading
 * @return the entries of {@code all} that match both, in their order
 */
std::vector<DictionaryEntry> filterDictionary(const std::vector<DictionaryEntry> &all, const std::string &field,
                                              const std::string &readingPrefix);

/**
 * Gives the place of the distributed table of hard words.
 *
 * @return $SLM_IME_HARD_WORDS, or /usr/share/slm-ime/hard_words.tsv when it is unset or empty; the file may not exist
 */
std::filesystem::path hardWordsPath();

/**
 * Reads a table.
 *
 * The lines that are no entry and not empty (comments, lines without a reading and a word) are not lost: they are put
 * in {@code others}, unchanged. A line end of CR LF is read as LF.
 *
 * @param path the table; a symbolic link is followed
 * @param others receives the lines that are no entry and not empty, in their order, when it is not null; it is not
 *        cleared first
 * @return the entries, in the order of the file; an empty list if the file is missing
 * @throws std::runtime_error if the path exists and cannot be read (no permission, a directory)
 */
std::vector<DictionaryEntry> readDictionary(const std::filesystem::path &path,
                                            std::vector<std::string> *others = nullptr);

/**
 * Reads the words of a file that the user loads into the dictionary: a table of this program, or the file that the
 * dictionary tool of Mozc exports.
 *
 * Both have the columns of {@link llmime::readDictionary}; Mozc writes the part of speech and the comment into the
 * columns of the kind and the field, where they stay. A word whose part of speech is "抑制単語" is skipped, because it
 * is a word that Mozc must not show. A byte order mark at the start of the file is ignored.
 *
 * @param path the file, in UTF-8
 * @param skipped receives the number of skipped lines: those without a reading and a word, those that are not UTF-8
 *        and the suppressed words. Empty lines and comments are not counted.
 * @return the words, in the order of the file
 * @throws std::runtime_error if the file is missing or cannot be read
 */
std::vector<DictionaryEntry> readWordList(const std::filesystem::path &path, size_t &skipped);

/**
 * Gives the place of the user dictionary.
 *
 * @return $XDG_DATA_HOME/slm-ime/user_dictionary.tsv, or ~/.local/share/slm-ime/user_dictionary.tsv when XDG_DATA_HOME
 *         is unset or empty (./.local/share/... when HOME is unset too). It is the place the engine reads, unless it is
 *         pointed to another file with SLM_IME_HINTS.
 */
std::filesystem::path userDictionaryPath();

/**
 * Writes a table to a temporary file next to the table and renames it over the table, so that the engine never reads
 * half a file.
 *
 * The temporary file is next to the file that {@code path} points to when {@code path} is a symbolic link, which
 * stays. A TAB or a line end in a cell becomes a space, and the file (and the directory, when made here) is for the
 * user only. A reading that starts with '#' is written with a TAB before it. The data is synchronised to the disk
 * before the rename; a failure to synchronise the directory afterwards is ignored.
 *
 * @param path the table to write; its directory is made if it is missing
 * @param entries the entries, written in order after {@code others}
 * @param others the lines that {@link llmime::readDictionary} left out, written first, as they are
 * @throws std::runtime_error if the file cannot be written or synchronised, the file cannot replace the old one, or a
 *         chain of symbolic links does not end; the old file is then left as it was
 */
void writeDictionary(const std::filesystem::path &path, const std::vector<DictionaryEntry> &entries,
                     const std::vector<std::string> &others = {});
}  // namespace llmime
