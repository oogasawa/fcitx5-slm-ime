// The window of slm-ime-dictionary: the words of the user dictionary in a table, to add, edit, delete, and to import
// from the distributed table of hard words. Saving writes the file and asks the engine to read it again.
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

/// True when the engine gives the word to the model as a hint: the rule of llmime::conversion::givenAsHint, whose
/// limits (kShortestReading, kFewestWordChars) the engine uses too.
bool givenAsHint(const DictionaryEntry &entry);

/// The editing window of the user dictionary.
class DictionaryWindow : public QMainWindow {
    Q_OBJECT
private:
    std::filesystem::path userFile_;
    std::filesystem::path hardWordsFile_;
    std::vector<std::string> otherLines_; // the lines of the file that are no entry (comments), written back by save()
    bool unreadable_ = false;             // the file exists and could not be read: save() leaves it as it is
    std::function<QString()> reload_;
    QTableWidget *table_;
    QLineEdit *filter_;
    QLabel *status_;
    QLabel *condition_;

public:
    /// `reload` is called after a save; it returns an empty string on success or the error text. The default
    /// calls org.fcitx.Fcitx.Controller1.ReloadAddonConfig("llm-ime") of fcitx5 over the session D-Bus.
    explicit DictionaryWindow(std::filesystem::path userFile, std::filesystem::path hardWordsFile,
                              std::function<QString()> reload = {}, QWidget *parent = nullptr);

    /// Appends a row.
    void addEntry(const DictionaryEntry &entry);
    /// The line that states what a word has to meet to be given to the model, with the engine's limits.
    QString condition() const;
    /// The rows of the table as entries (rows with an empty reading or word are left out).
    std::vector<DictionaryEntry> entries() const;
    /// Adds the entries not yet in the table; returns how many were added (the table is not saved).
    size_t importEntries(const std::vector<DictionaryEntry> &chosen);
    /// True when the row is marked as not given to the model as a hint (grey, with a tooltip).
    bool rowMarked(int row) const;
    /// Writes the file and calls the reload; returns true when both worked. The result is shown in the window. A file
    /// that could not be read when the window opened is not written (its words would be lost).
    bool save();
    /// The text shown at the bottom.
    QString status() const;

public slots:
    /// Appends an empty row and starts editing its reading.
    void addRow();
    /// Deletes the selected rows.
    void deleteRows();
    /// Opens the list of the distributed hard words to choose from and adds the chosen ones.
    void importFromHardWords();

private:
    /// Shows only the rows whose reading or word holds `text`.
    void applyFilter(const QString &text);
    /// Replaces the rows of the table with `entries`.
    void fill(const std::vector<DictionaryEntry> &entries);
    /// Marks the row (grey, with a tooltip) when the engine would not give its word to the model as a hint.
    void mark(int row);
};

/// The default reload: asks fcitx5 to call reloadConfig() of the addon `llm-ime`.
QString reloadThroughFcitx5();
}  // namespace llmime
