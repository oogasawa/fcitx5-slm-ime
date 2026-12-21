// The user dictionary file and its editing window, without a display (QT_QPA_PLATFORM=offscreen).
#include "userdict/dictionary-window.h"

#include <QApplication>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>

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
    fs::path hard = dir / "hard_words.tsv";
    fs::create_directories(dir);
    {
        std::ofstream h(hard);
        h << "あおもりけん\t青森県\trare\t\n"
             "いそうがん\t位相顔\trare\tmedicine\n"
             "いそうけつ\t異常結\trare\tmedicine\n"
             "あゆついしょう\t阿諛追従\tyoji\t\n";
    }

    // The file functions
    CHECK(readDictionary(user).empty(), "a missing file is an empty dictionary");
    std::vector<DictionaryEntry> all = readDictionary(hard);
    CHECK(all.size() == 4, "four hard words");
    CHECK(fieldsOf(all) == std::vector<std::string>{"medicine"}, "one field");
    CHECK(filterDictionary(all, "medicine", "").size() == 2, "filter by field");
    CHECK(filterDictionary(all, "", "あ").size() == 2, "filter by reading");
    CHECK(filterDictionary(all, "medicine", "いそうが").size() == 1, "filter by both");

    int reloads = 0;
    QString reloadError;
    DictionaryWindow window(user, hard, [&] { ++reloads; return reloadError; });
    CHECK(window.entries().empty(), "the window starts empty");

    // Add a word and save: the file is written and the reload is asked for
    window.addEntry({"こうみゃくそ", "硬脈素", "", ""});
    CHECK(window.save(), "save works");
    CHECK(reloads == 1, "the reload was asked for once");
    CHECK(slurp(user) == "こうみゃくそ\t硬脈素\n", "the file holds the word");

    // Import only the selected words, and not twice
    size_t added = window.importEntries({all[1], all[3]});
    CHECK(added == 2, "two words imported");
    CHECK(window.importEntries({all[1]}) == 0, "a word already there is not added again");
    CHECK(window.entries().size() == 3, "three words in the table");
    CHECK(window.save(), "save after import");
    std::vector<DictionaryEntry> now = readDictionary(user);
    CHECK(now.size() == 3 && now[1] == all[1] && now[2] == all[3], "only the chosen words were written");

    // A reload that fails is reported, and the file is still written
    reloadError = "no fcitx5";
    CHECK(!window.save(), "a failing reload is reported");
    CHECK(window.status().contains("no fcitx5"), "the status says why");

    // A window opened later sees the file
    DictionaryWindow again(user, hard, [] { return QString(); });
    CHECK(again.entries().size() == 3, "the saved words come back");

    fs::remove_all(dir);
    if (failures) return 1;
    std::printf("dictionary-window-test: all passed\n");
    return 0;
}
