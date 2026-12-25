/**
 * @file
 * The window of slm-ime-dictionary: the words of the user dictionary in a table, to add, edit, delete, and to import
 * from the distributed table of hard words or from a file. Saving writes the file and asks the engine to read it again.
 *
 * The window is a Qt widget: create it and call its functions on the thread of the Qt event loop only.
 */
#pragma once

#include "user-dictionary-file.h"

#include <QMainWindow>
#include <QString>
#include <filesystem>
#include <functional>

class QTableWidget;
class QLineEdit;
class QLabel;

namespace llmime {

/**
 * Tells whether the engine gives a word to the model as a hint: the rule of {@link llmime::conversion::givenAsHint},
 * whose limits (kShortestReading, kFewestWordChars) the engine uses too.
 *
 * @param entry the entry; only its reading and word count
 * @return true if the reading and the word are long enough to be given as a hint
 */
bool givenAsHint(const DictionaryEntry &entry);

/**
 * The editing window of the user dictionary: a table of the words (reading, word, kind, field), a search field, and
 * buttons to add, delete, import, load, write and save.
 *
 * It is made by {@code main} of slm-ime-dictionary and by the tests, and uses {@link llmime::readDictionary} and
 * {@link llmime::writeDictionary}. A row whose reading and word the engine would not give to the model is shown in
 * grey with a tooltip.
 */
class DictionaryWindow : public QMainWindow {
    Q_OBJECT
private:
    /** The user dictionary that is edited and saved. */
    std::filesystem::path userFile_;
    /** The distributed table that the import dialog lists. */
    std::filesystem::path hardWordsFile_;
    /** The lines of the file that are no entry (comments), written back by save(). */
    std::vector<std::string> otherLines_;
    /** True when the file exists and could not be read: save() leaves it as it is. */
    bool unreadable_ = false;
    /** Called after a save; gives an empty string on success or the error text. */
    std::function<QString()> reload_;
    /** The table of the words; owned by the window through Qt's parent. */
    QTableWidget *table_;
    /** The search field above the table; owned by the window through Qt's parent. */
    QLineEdit *filter_;
    /** The line at the bottom that shows the result of the last action. */
    QLabel *status_;
    /** The line above the table that states what a word has to meet to be given to the model. */
    QLabel *condition_;

public:
    /**
     * Makes the window and fills the table from the user dictionary.
     *
     * If the file exists but cannot be read, the table stays empty and save() will not write, so that the file is not
     * replaced; the status line says why.
     *
     * @param userFile the user dictionary to edit; a missing file gives an empty table
     * @param hardWordsFile the distributed table of hard words to import from
     * @param reload called after a save; it returns an empty string on success or the error text. The default
     *        (empty) is {@link llmime::reloadThroughFcitx5}.
     * @param parent the parent widget, or null
     */
    explicit DictionaryWindow(std::filesystem::path userFile, std::filesystem::path hardWordsFile,
                              std::function<QString()> reload = {}, QWidget *parent = nullptr);

    /**
     * Appends a row and marks it when its word would not be given to the model.
     *
     * @param entry the entry to show
     */
    void addEntry(const DictionaryEntry &entry);
    /**
     * Gives the line that states what a word has to meet to be given to the model, with the engine's limits.
     *
     * @return the translated sentence
     */
    QString condition() const;
    /**
     * Gives the rows of the table as entries, with the spaces around each cell cut off.
     *
     * @return the entries in the order of the rows, including rows hidden by the search; rows with an empty reading or
     *         word are left out
     */
    std::vector<DictionaryEntry> entries() const;
    /**
     * Adds the entries that are not yet in the table; the table is not saved.
     *
     * @param chosen the entries to add; one that has the reading and the word of a row, whatever its kind and field,
     *        is not added
     * @return the number of rows added
     */
    size_t importEntries(const std::vector<DictionaryEntry> &chosen);
    /**
     * Adds the words of a file that are not yet in the table; the table is not saved. The status line says how many
     * words were added, how many were there already and how many lines were skipped, or why the file cannot be read.
     *
     * @param file a file that {@link llmime::readWordList} reads
     * @return true if the file was read, also when it had no new word
     */
    bool loadFile(const std::filesystem::path &file);
    /**
     * Tells whether a row is marked as not given to the model as a hint (grey, with a tooltip).
     *
     * @param row the index of the row, from 0
     * @return true if the first cell of the row has a tooltip; false for it has none, and for a row that does not
     *         exist
     */
    bool rowMarked(int row) const;
    /**
     * Writes the file and calls the reload. The result is shown in the status line.
     *
     * @return true if the file was written and the reload gave no error; false if the file could not be read when the
     *         window opened (it is not written then, because its words would be lost), the file could not be written,
     *         or the reload gave an error (the file is written in that case)
     */
    bool save();
    /**
     * Gives the text shown at the bottom.
     *
     * @return the text of the status line
     */
    QString status() const;
    /**
     * Writes the words of the table, saved or not, to a file, which loadFile() reads. The user dictionary is not
     * changed. The status line says how many words were written, or why the file cannot be written.
     *
     * @param file the file to write; it is replaced if it exists
     * @return true if the file was written
     */
    bool writeFile(const std::filesystem::path &file);

public slots:
    /**
     * Appends an empty row and starts editing its reading.
     */
    void addRow();
    /**
     * Deletes the selected rows from the table; the file is not changed until save().
     */
    void deleteRows();
    /**
     * Opens the list of the distributed hard words to choose from and adds the chosen ones to the table.
     *
     * The dialog blocks the window until it is closed. If the table of hard words cannot be read or is empty, the
     * status line says so and no dialog opens. The file is not changed until save().
     */
    void importFromHardWords();
    /**
     * Lets the user choose a file and gives it to loadFile(); does nothing when the dialog is cancelled.
     */
    void loadFromFile();
    /**
     * Lets the user choose a file name and gives it to writeFile(); does nothing when the dialog is cancelled.
     */
    void writeToFile();

private:
    /**
     * Shows only the rows whose reading or word holds a text.
     *
     * @param text the text to look for in the reading and the word; empty shows every row
     */
    void applyFilter(const QString &text);
    /**
     * Replaces the rows of the table.
     *
     * @param entries the entries to show, in order
     */
    void fill(const std::vector<DictionaryEntry> &entries);
    /**
     * Marks a row (grey, with a tooltip) when the engine would not give its word to the model as a hint; clears the
     * mark otherwise.
     *
     * @param row the index of the row, from 0; it must exist
     */
    void mark(int row);
};

/**
 * The default reload: asks fcitx5 to call reloadConfig() of the addon {@code llm-ime}, through
 * org.fcitx.Fcitx.Controller1.ReloadAddonConfig over the session D-Bus.
 *
 * The call waits for the answer on the calling thread.
 *
 * @return an empty string on success; the error text of D-Bus if the call failed; a message that fcitx5 is not
 *         running if it is not on the bus (the engine then reads the file when it starts next)
 */
QString reloadThroughFcitx5();
}  // namespace llmime
