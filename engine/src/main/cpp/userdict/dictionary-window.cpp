#include "dictionary-window.h"

#include "conversion/dictionary-hints.h"
#include "conversion/text.h"

#include <QAbstractItemView>
#include <QComboBox>
#include <QDBusConnection>
#include <QDBusInterface>
#include <QDBusReply>
#include <QDialog>
#include <QDialogButtonBox>
#include <QDir>
#include <QFileDialog>
#include <QHBoxLayout>
#include <QHeaderView>
#include <QLabel>
#include <QLineEdit>
#include <QPalette>
#include <QPushButton>
#include <QSignalBlocker>
#include <QTableWidget>
#include <QVBoxLayout>
#include <algorithm>
#include <libintl.h>
#include <utility>

namespace llmime {

namespace {

/**
 * Reads a cell of a table.
 *
 * @param t the table
 * @param row the row, from 0
 * @param col the column, from 0
 * @return the text of the cell without the spaces around it; empty when the cell does not exist
 */
QString text(const QTableWidget *t, int row, int col) {
    const QTableWidgetItem *item = t->item(row, col);
    return item ? item->text().trimmed() : QString();
}

/**
 * Translates a message in the gettext domain of the package ("fcitx5-slm-ime").
 *
 * @param msg the English message
 * @return the translation in the current locale; {@code msg} itself when there is none
 */
QString tr_(const char *msg) { return QString::fromUtf8(dgettext("fcitx5-slm-ime", msg)); }

/**
 * The most rows of the distributed hard words that the import dialog lists; the rows after it are not shown, and the
 * user is told to narrow the search. A larger value lists more words at once and makes the dialog slower to fill.
 * Chosen by hand; no measurement is recorded.
 */
constexpr size_t kMaxImportRows = 5000;

/**
 * Builds the sentence that states the conditions of a hint, with the limits the engine uses.
 *
 * @return the translated sentence with the shortest reading (in kana) and the fewest characters of a word filled in
 */
QString conditionText() {
    return tr_("Only words whose reading has at least %1 kana and whose word has at least %2 characters are given to "
               "the model as hints; other rows are shown in grey and ignored.")
        .arg(llmime::conversion::kShortestReading)
        .arg(llmime::conversion::kFewestWordChars);
}
}  // namespace

bool givenAsHint(const DictionaryEntry &entry) {
    return conversion::givenAsHint(conversion::toU32(entry.reading), conversion::toU32(entry.word));
}

QString reloadThroughFcitx5() {
    QDBusInterface fcitx("org.fcitx.Fcitx5", "/controller", "org.fcitx.Fcitx.Controller1",
                         QDBusConnection::sessionBus());
    if (!fcitx.isValid()) return tr_("fcitx5 is not running; the engine reads the file when it starts next");
    QDBusReply<void> reply = fcitx.call("ReloadAddonConfig", "llm-ime");
    return reply.isValid() ? QString() : reply.error().message();
}

DictionaryWindow::DictionaryWindow(std::filesystem::path userFile, std::filesystem::path hardWordsFile,
                                   std::function<QString()> reload, QWidget *parent)
    : QMainWindow(parent), userFile_(std::move(userFile)), hardWordsFile_(std::move(hardWordsFile)),
      reload_(reload ? std::move(reload) : std::function<QString()>(reloadThroughFcitx5)) {
    setWindowTitle(tr_("SLM IME user dictionary"));
    auto *central = new QWidget(this);
    auto *layout = new QVBoxLayout(central);

    filter_ = new QLineEdit(central);
    filter_->setPlaceholderText(tr_("Search by reading or word"));
    layout->addWidget(filter_);

    condition_ = new QLabel(conditionText(), central);
    condition_->setWordWrap(true);
    layout->addWidget(condition_);

    table_ = new QTableWidget(0, 4, central);
    table_->setHorizontalHeaderLabels(
        {tr_("Reading (hiragana)"), tr_("Word"), tr_("Kind"), tr_("Field")});
    table_->setColumnWidth(0, 260);
    table_->setColumnWidth(1, 260);
    table_->horizontalHeader()->setStretchLastSection(true);
    table_->setSelectionBehavior(QAbstractItemView::SelectRows);
    layout->addWidget(table_);

    auto *buttons = new QHBoxLayout;
    auto *add = new QPushButton(tr_("Add"), central);
    auto *del = new QPushButton(tr_("Delete selected"), central);
    auto *imp = new QPushButton(tr_("Import from the hard words..."), central);
    auto *load = new QPushButton(tr_("Load from a file..."), central);
    auto *write = new QPushButton(tr_("Write to a file..."), central);
    auto *saveButton = new QPushButton(tr_("Save"), central);
    for (QPushButton *b : {add, del, imp, load, write}) buttons->addWidget(b);
    buttons->addStretch();
    buttons->addWidget(saveButton);
    layout->addLayout(buttons);

    status_ = new QLabel(central);
    layout->addWidget(status_);
    setCentralWidget(central);
    resize(860, 480);

    connect(add, &QPushButton::clicked, this, &DictionaryWindow::addRow);
    connect(del, &QPushButton::clicked, this, &DictionaryWindow::deleteRows);
    connect(imp, &QPushButton::clicked, this, &DictionaryWindow::importFromHardWords);
    connect(load, &QPushButton::clicked, this, &DictionaryWindow::loadFromFile);
    connect(write, &QPushButton::clicked, this, &DictionaryWindow::writeToFile);
    connect(saveButton, &QPushButton::clicked, this, [this] { save(); });
    connect(filter_, &QLineEdit::textChanged, this, &DictionaryWindow::applyFilter);

    QString opened = tr_("Edit the words, then press Save.");
    try {
        fill(readDictionary(userFile_, &otherLines_));
    } catch (const std::exception &e) {
        // Not shown as empty: saving would replace the file that could not be read
        unreadable_ = true;
        opened = tr_("Cannot read ") + QString::fromUtf8(e.what()).replace(QStringLiteral("cannot read "), QString()) +
                 tr_(". Nothing is saved, so that the file stays as it is.");
    }
    connect(table_, &QTableWidget::itemChanged, this, [this](QTableWidgetItem *item) { mark(item->row()); });
    status_->setText(opened);
}

void DictionaryWindow::addRow() {
    table_->insertRow(table_->rowCount());
    for (int c = 0; c < 4; ++c) table_->setItem(table_->rowCount() - 1, c, new QTableWidgetItem());
    table_->setCurrentCell(table_->rowCount() - 1, 0);
    table_->editItem(table_->item(table_->rowCount() - 1, 0));
}

void DictionaryWindow::applyFilter(const QString &needle) {
    for (int r = 0; r < table_->rowCount(); ++r) {
        bool show = needle.isEmpty() || text(table_, r, 0).contains(needle) || text(table_, r, 1).contains(needle);
        table_->setRowHidden(r, !show);
    }
}

QString DictionaryWindow::condition() const { return condition_->text(); }

void DictionaryWindow::deleteRows() {
    QList<int> rows;
    for (const QModelIndex &i : table_->selectionModel()->selectedRows()) rows.append(i.row());
    std::sort(rows.begin(), rows.end(), std::greater<int>());
    for (int r : rows) table_->removeRow(r);
}

std::vector<DictionaryEntry> DictionaryWindow::entries() const {
    std::vector<DictionaryEntry> out;
    for (int r = 0; r < table_->rowCount(); ++r) {
        DictionaryEntry e{text(table_, r, 0).toStdString(), text(table_, r, 1).toStdString(),
                          text(table_, r, 2).toStdString(), text(table_, r, 3).toStdString()};
        if (e.reading.empty() || e.word.empty()) continue;
        out.push_back(std::move(e));
    }
    return out;
}

// The signals of the table are blocked while the row is changed, so that the change does not call mark() again.
void DictionaryWindow::mark(int row) {
    DictionaryEntry e{text(table_, row, 0).toStdString(), text(table_, row, 1).toStdString(), "", ""};
    bool given = givenAsHint(e);
    QBrush grey(table_->palette().color(QPalette::Disabled, QPalette::Text));
    QString tip = given ? QString() : tr_("Not given to the model as a hint");
    QSignalBlocker blocker(table_);
    for (int c = 0; c < 4; ++c) {
        QTableWidgetItem *item = table_->item(row, c);
        if (!item) continue;
        item->setForeground(given ? QBrush() : grey);
        item->setToolTip(tip);
    }
}

void DictionaryWindow::addEntry(const DictionaryEntry &e) {
    int row = table_->rowCount();
    table_->insertRow(row);
    const QString cells[4] = {QString::fromStdString(e.reading), QString::fromStdString(e.word),
                              QString::fromStdString(e.kind), QString::fromStdString(e.field)};
    for (int c = 0; c < 4; ++c) table_->setItem(row, c, new QTableWidgetItem(cells[c]));
    mark(row);
}

void DictionaryWindow::fill(const std::vector<DictionaryEntry> &entries) {
    table_->setRowCount(0);
    for (const DictionaryEntry &e : entries) addEntry(e);
}

size_t DictionaryWindow::importEntries(const std::vector<DictionaryEntry> &chosen) {
    std::vector<DictionaryEntry> now = entries();
    size_t before = now.size();
    size_t added = addMissing(now, chosen);
    for (size_t i = before; i < now.size(); ++i) addEntry(now[i]);
    return added;
}

void DictionaryWindow::importFromHardWords() {
    std::vector<DictionaryEntry> all;
    try {
        all = readDictionary(hardWordsFile_);
    } catch (const std::exception &e) {
        status_->setText(QString::fromUtf8(e.what()));
        return;
    }
    if (all.empty()) {
        status_->setText(tr_("No hard words found in ") + QString::fromStdString(hardWordsFile_.string()));
        return;
    }
    QDialog dialog(this);
    dialog.setWindowTitle(tr_("Import from the hard words"));
    auto *layout = new QVBoxLayout(&dialog);
    auto *top = new QHBoxLayout;
    auto *field = new QComboBox(&dialog);
    field->addItem(tr_("(all fields)"), QString());
    for (const std::string &f : fieldsOf(all)) field->addItem(QString::fromStdString(f), QString::fromStdString(f));
    auto *prefix = new QLineEdit(&dialog);
    prefix->setPlaceholderText(tr_("Reading starts with"));
    top->addWidget(field);
    top->addWidget(prefix);
    layout->addLayout(top);
    auto *list = new QTableWidget(0, 4, &dialog);
    list->setHorizontalHeaderLabels({tr_("Reading (hiragana)"), tr_("Word"), tr_("Kind"), tr_("Field")});
    list->setSelectionBehavior(QAbstractItemView::SelectRows);
    list->setSelectionMode(QAbstractItemView::ExtendedSelection);
    list->setEditTriggers(QAbstractItemView::NoEditTriggers);
    layout->addWidget(list);
    auto *note = new QLabel(&dialog);
    layout->addWidget(note);
    auto *box = new QDialogButtonBox(QDialogButtonBox::Ok | QDialogButtonBox::Cancel, &dialog);
    layout->addWidget(box);
    connect(box, &QDialogButtonBox::accepted, &dialog, &QDialog::accept);
    connect(box, &QDialogButtonBox::rejected, &dialog, &QDialog::reject);

    std::vector<DictionaryEntry> shown;
    auto refill = [&] {
        shown = filterDictionary(all, field->currentData().toString().toStdString(), prefix->text().toStdString());
        size_t n = std::min(shown.size(), kMaxImportRows);
        list->setRowCount(0);
        for (size_t i = 0; i < n; ++i) {
            list->insertRow(static_cast<int>(i));
            const DictionaryEntry &e = shown[i];
            const QString cells[4] = {QString::fromStdString(e.reading), QString::fromStdString(e.word),
                                      QString::fromStdString(e.kind), QString::fromStdString(e.field)};
            for (int c = 0; c < 4; ++c) list->setItem(static_cast<int>(i), c, new QTableWidgetItem(cells[c]));
        }
        note->setText(shown.size() > n ? tr_("Only the first rows are shown; narrow the search.") : QString());
    };
    connect(field, QOverload<int>::of(&QComboBox::currentIndexChanged), &dialog, refill);
    connect(prefix, &QLineEdit::textChanged, &dialog, refill);
    refill();
    dialog.resize(640, 480);
    if (dialog.exec() != QDialog::Accepted) return;
    std::vector<DictionaryEntry> chosen;
    for (const QModelIndex &i : list->selectionModel()->selectedRows()) chosen.push_back(shown[i.row()]);
    size_t added = importEntries(chosen);
    status_->setText(QString::number(added) + tr_(" words added; press Save to use them."));
}

bool DictionaryWindow::loadFile(const std::filesystem::path &file) {
    std::vector<DictionaryEntry> words;
    size_t skipped = 0;
    try {
        words = readWordList(file, skipped);
    } catch (const std::exception &e) {
        status_->setText(tr_("Not loaded: ") + QString::fromUtf8(e.what()));
        return false;
    }
    const size_t added = importEntries(words);
    status_->setText(tr_("%1 words added, %2 already there, %3 lines skipped. Press Save to use the words.")
                         .arg(added).arg(words.size() - added).arg(skipped));
    return true;
}

void DictionaryWindow::loadFromFile() {
    const QString file = QFileDialog::getOpenFileName(this, tr_("Load words from a file"), QDir::homePath(),
                                                      tr_("Word lists (*.tsv *.txt);;All files (*)"));
    if (!file.isEmpty()) loadFile(file.toStdString());
}

bool DictionaryWindow::rowMarked(int row) const {
    const QTableWidgetItem *item = table_->item(row, 0);
    return item && !item->toolTip().isEmpty();
}

bool DictionaryWindow::save() {
    if (unreadable_) {
        status_->setText(tr_("Not saved: the file could not be read, and saving would replace it."));
        return false;
    }
    try {
        writeDictionary(userFile_, entries(), otherLines_);
    } catch (const std::exception &e) {
        status_->setText(tr_("Not saved: ") + QString::fromUtf8(e.what()));
        return false;
    }
    QString error = reload_();
    if (!error.isEmpty()) {
        status_->setText(tr_("Saved, but the engine was not told: ") + error);
        return false;
    }
    status_->setText(tr_("Saved; the engine reads the words again."));
    return true;
}

QString DictionaryWindow::status() const { return status_->text(); }

bool DictionaryWindow::writeFile(const std::filesystem::path &file) {
    const std::vector<DictionaryEntry> words = entries();
    try {
        writeDictionary(file, words);
    } catch (const std::exception &e) {
        status_->setText(tr_("Not written: ") + QString::fromUtf8(e.what()));
        return false;
    }
    status_->setText(tr_("%1 words written to %2").arg(words.size()).arg(QString::fromStdString(file.string())));
    return true;
}

void DictionaryWindow::writeToFile() {
    const QString file = QFileDialog::getSaveFileName(this, tr_("Write the words to a file"),
                                                      QDir::home().filePath(QStringLiteral("slm-ime-words.tsv")),
                                                      tr_("Word lists (*.tsv *.txt);;All files (*)"));
    if (!file.isEmpty()) writeFile(file.toStdString());
}
}  // namespace llmime
