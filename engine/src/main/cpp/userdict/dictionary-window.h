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

class DictionaryWindow : public QMainWindow {
    Q_OBJECT
public:
    /// `reload` is called after a save; it returns an empty string on success or the error text. The default
    /// calls org.fcitx.Fcitx.Controller1.ReloadAddonConfig("llm-ime") of fcitx5 over the session D-Bus.
    explicit DictionaryWindow(std::filesystem::path userFile, std::filesystem::path hardWordsFile,
                              std::function<QString()> reload = {}, QWidget *parent = nullptr);

    /// The rows of the table as entries (rows with an empty reading or word are left out).
    std::vector<DictionaryEntry> entries() const;
    /// Appends a row.
    void addEntry(const DictionaryEntry &entry);
    /// Adds the entries not yet in the table; returns how many were added (the table is not saved).
    size_t importEntries(const std::vector<DictionaryEntry> &chosen);
    /// Writes the file and calls the reload; returns true when both worked. The result is shown in the window.
    bool save();
    /// The text shown at the bottom.
    QString status() const;

public slots:
    void addRow();
    void deleteRows();
    void importFromHardWords();

private:
    void fill(const std::vector<DictionaryEntry> &entries);
    void applyFilter(const QString &text);

    std::filesystem::path userFile_;
    std::filesystem::path hardWordsFile_;
    std::function<QString()> reload_;
    QTableWidget *table_;
    QLineEdit *filter_;
    QLabel *status_;
};

/// The default reload: asks fcitx5 to call reloadConfig() of the addon `llm-ime`.
QString reloadThroughFcitx5();

}  // namespace llmime
