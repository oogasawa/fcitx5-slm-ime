// The user dictionary file and its editing window, without a display (QT_QPA_PLATFORM=offscreen).
#include "userdict/dictionary-window.h"

#include "conversion/dictionary-hints.h"

#include <QApplication>
#include <QTableWidget>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <unistd.h>

using namespace llmime;
namespace fs = std::filesystem;

static int failures = 0;
#define CHECK(cond, msg) do { if (!(cond)) { std::printf("FAIL %s\n", msg); ++failures; } } while (0)

static std::string slurp(const fs::path &p) {
    std::ifstream in(p);
    return {std::istreambuf_iterator<char>(in), {}};
}

int main(int argc, char **argv) {
    qputenv("QT_QPA_PLATFORM", "offscreen");
    QApplication app(argc, argv);
    fs::path dir = fs::temp_directory_path() / ("dictionary-window-test-" + std::to_string(::getpid()));
    fs::remove_all(dir);
    fs::path user = dir / "slm-ime" / "user_dictionary.tsv";
    fs::create_directories(dir);

    // The file functions
    CHECK(readDictionary(user).empty(), "a missing file is an empty dictionary");

    int reloads = 0;
    QString reloadError;
    DictionaryWindow window(user, [&] { ++reloads; return reloadError; });
    CHECK(window.entries().empty(), "the window starts empty");

    // Add a word and save: the file is written and the reload is asked for
    window.addEntry({"こうみゃくそ", "硬脈素", "", ""});
    CHECK(window.save(), "save works");
    CHECK(reloads == 1, "the reload was asked for once");
    CHECK(slurp(user) == "こうみゃくそ\t硬脈素\n", "the file holds the word");

    // Kind and field are kept
    const std::vector<DictionaryEntry> more = {{"いそうがん", "位相顔", "rare", "medicine"},
                                               {"あゆついしょう", "阿諛追従", "yoji", ""}};
    for (const DictionaryEntry &e : more) window.addEntry(e);
    CHECK(window.entries().size() == 3, "three words in the table");
    CHECK(window.save(), "save with kind and field");
    std::vector<DictionaryEntry> now = readDictionary(user);
    CHECK(now.size() == 3 && now[1] == more[0] && now[2] == more[1], "the words were written with kind and field");

    // A reload that fails is reported, and the file is still written
    reloadError = "no fcitx5";
    CHECK(!window.save(), "a failing reload is reported");
    CHECK(window.status().contains("no fcitx5"), "the status says why");

    // A window opened later sees the file
    DictionaryWindow again(user, [] { return QString(); });
    CHECK(again.entries().size() == 3, "the saved words come back");

    // The condition for a hint: the text states the limits of the engine, and the rows that fail it are marked
    {
        DictionaryWindow marks(user, [] { return QString(); });
        namespace cv = llmime::conversion;
        CHECK(cv::kShortestReading == 5 && cv::kFewestWordChars == 3, "the limits of the engine of version 2.5");
        CHECK(marks.condition().contains(QString::number(cv::kShortestReading)), "the text has the reading limit");
        CHECK(marks.condition().contains(QString::number(cv::kFewestWordChars)), "the text has the word limit");
        CHECK(givenAsHint({"こうみゃくそ", "硬脈素", "", ""}), "6 kana and 3 characters are given");
        CHECK(givenAsHint({"かがくしつ", "化学室", "", ""}), "a reading of 5 kana (かがくしつ, 化学室) is given");
        CHECK(!givenAsHint({"けんがく", "見学者", "", ""}), "a reading of 4 kana is not given");
        CHECK(!givenAsHint({"こうみゃくそ", "硬脈", "", ""}), "a word of 2 characters is not given");
        int first = static_cast<int>(marks.entries().size());
        marks.addEntry({"けんがく", "見学者", "", ""});       // 4 kana (12 bytes): short reading
        marks.addEntry({"こうみゃくそ", "硬脈", "", ""});       // word of 2 characters (6 bytes)
        marks.addEntry({"かがくしつ", "化学室", "", ""});       // 5 kana and 3 characters: meets both
        CHECK(marks.rowMarked(first), "the reading of 4 kana is marked");
        CHECK(marks.rowMarked(first + 1), "the short word is marked");
        CHECK(!marks.rowMarked(first + 2), "かがくしつ, 化学室 is not marked");
        auto *table = marks.findChild<QTableWidget *>();
        CHECK(table != nullptr, "the table is there");
        if (table) {
            CHECK(!table->item(first, 1)->toolTip().isEmpty(), "the marked row has a tooltip");
            CHECK(table->item(first + 2, 1)->toolTip().isEmpty(), "the long row has no tooltip");
            table->item(first, 0)->setText("けんがくしゃ");      // the edit makes the reading long enough (6 kana)
            CHECK(!marks.rowMarked(first), "the mark goes when the reading is edited long enough");
            table->item(first + 2, 1)->setText("硬");              // the edit makes the word too short
            CHECK(marks.rowMarked(first + 2), "the mark comes when the word is edited too short");
        }
    }

    fs::remove_all(dir);
    // a TAB or a line end typed into a cell must not split the word when the file is read again
    {
        fs::path tabs = dir / "tabs" / "user_dictionary.tsv";
        writeDictionary(tabs, {{"よみ", "a\tb\nc", "", ""}});
        std::vector<DictionaryEntry> back = readDictionary(tabs);
        CHECK(back.size() == 1, "a word with a TAB and a line end is one entry after reading");
        CHECK(back.size() == 1 && back[0].word == "a b c" && back[0].kind.empty(),
              "TAB and line end in a word become spaces");
        // the file and the directory it made are for the user only (the words are the user's own)
        CHECK((fs::status(tabs).permissions() & (fs::perms::group_all | fs::perms::others_all)) == fs::perms::none,
              "the dictionary file is owner-only");
        CHECK((fs::status(tabs.parent_path()).permissions() & (fs::perms::group_all | fs::perms::others_all)) ==
                  fs::perms::none,
              "the directory made for the dictionary is owner-only");
    }

    // A file that exists but cannot be read is not shown as empty, and saving does not overwrite it (the words in it
    // would be lost)
    {
        fs::path asDirectory = dir / "as-directory" / "user_dictionary.tsv";
        fs::create_directories(asDirectory);
        bool threw = false;
        try {
            readDictionary(asDirectory);
        } catch (const std::exception &) {
            threw = true;
        }
        CHECK(threw, "a directory in place of the dictionary cannot be read");
        DictionaryWindow window(asDirectory, [] { return QString(); });
        CHECK(window.status().startsWith("Cannot read"), "the window says that the file cannot be read");
        CHECK(!window.save(), "the window does not save over a file it could not read");

        if (::geteuid() == 0) {
            std::printf("SKIP an unreadable file (root can read any file)\n");
        } else {
            fs::path locked = dir / "locked" / "user_dictionary.tsv";
            fs::create_directories(locked.parent_path());
            const std::string words = "よみよみよみ\t単語単語\n";
            std::ofstream(locked) << words;
            fs::permissions(locked, fs::perms::none);
            DictionaryWindow shut(locked, [] { return QString(); });
            CHECK(shut.status().startsWith("Cannot read"), "the window says that the unreadable file cannot be read");
            CHECK(!shut.save(), "the window does not save over an unreadable file");
            fs::permissions(locked, fs::perms::owner_read | fs::perms::owner_write);
            CHECK(slurp(locked) == words, "the unreadable file is not changed");
        }
    }
    // The lines that are no entries (comments, text without a TAB) stay in the file when it is saved again
    {
        fs::path notes = dir / "notes" / "user_dictionary.tsv";
        fs::create_directories(notes.parent_path());
        std::ofstream(notes) << "# my words\nよみよみよみ\t単語単語\nthis line has no tab\n\n";
        DictionaryWindow window(notes, [] { return QString(); });
        CHECK(window.save(), "the file with comments is saved");
        std::string after = slurp(notes);
        CHECK(after.find("# my words\n") != std::string::npos, "the comment line is kept when saving");
        CHECK(after.find("this line has no tab\n") != std::string::npos, "the line without a TAB is kept when saving");
        CHECK(readDictionary(notes).size() == 1, "the entry is still one");
    }
    if (failures) return 1;
    std::printf("dictionary-window-test: all passed\n");
    return 0;
}
