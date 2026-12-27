#include "user-dictionary-file.h"

#include <algorithm>
#include <cstdlib>
#include <fstream>
#include <stdexcept>
#include <unistd.h>

namespace llmime {

std::vector<DictionaryEntry> readDictionary(const std::filesystem::path &path, std::vector<std::string> *others) {
    std::vector<DictionaryEntry> out;
    std::error_code ec;
    std::filesystem::file_type type = std::filesystem::status(path, ec).type();
    if (type == std::filesystem::file_type::not_found) return out;
    std::ifstream in(path);
    if (type != std::filesystem::file_type::regular || !in) {
        throw std::runtime_error("cannot read " + path.string());
    }
    std::string line;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty()) continue;
        std::vector<std::string> cols(1);
        for (char c : line) {
            if (c == '\t') cols.emplace_back(); else cols.back() += c;
        }
        if (line[0] == '#' || cols.size() < 2 || cols[0].empty() || cols[1].empty()) {
            if (others) others->push_back(line);
            continue;
        }
        DictionaryEntry e{cols[0], cols[1], cols.size() > 2 ? cols[2] : "", cols.size() > 3 ? cols[3] : ""};
        out.push_back(std::move(e));
    }
    return out;
}

namespace {

// The text of a cell with each TAB and line end replaced by a space, so that it stays in its column of the file.
std::string oneCell(std::string text) {
    std::replace_if(text.begin(), text.end(), [](char c) { return c == '\t' || c == '\n' || c == '\r'; }, ' ');
    return text;
}
}  // namespace

std::filesystem::path userDictionaryPath() {
    const char *xdg = std::getenv("XDG_DATA_HOME");
    const char *home = std::getenv("HOME");
    std::filesystem::path base = (xdg && *xdg) ? std::filesystem::path(xdg)
                                 : std::filesystem::path(home ? home : ".") / ".local" / "share";
    return base / "slm-ime" / "user_dictionary.tsv";
}

void writeDictionary(const std::filesystem::path &path, const std::vector<DictionaryEntry> &entries,
                     const std::vector<std::string> &others) {
    std::error_code ec;
    namespace fs = std::filesystem;
    // The words are the user's own: a directory made here and the file are for the user only
    if (path.has_parent_path() && fs::create_directories(path.parent_path(), ec)) {
        fs::permissions(path.parent_path(), fs::perms::owner_all, ec);
    }
    std::filesystem::path tmp = path;
    tmp += ".tmp" + std::to_string(::getpid());
    {
        std::ofstream out(tmp, std::ios::trunc);
        if (!out) throw std::runtime_error("cannot write " + tmp.string());
        fs::permissions(tmp, fs::perms::owner_read | fs::perms::owner_write, ec);
        for (const std::string &line : others) out << line << '\n';
        for (const DictionaryEntry &e : entries) {
            out << oneCell(e.reading) << '\t' << oneCell(e.word);
            if (!e.kind.empty() || !e.field.empty()) out << '\t' << oneCell(e.kind);
            if (!e.field.empty()) out << '\t' << oneCell(e.field);
            out << '\n';
        }
        out.flush();
        if (!out) throw std::runtime_error("cannot write " + tmp.string());
    }
    std::filesystem::rename(tmp, path, ec);
    if (ec) {
        std::filesystem::remove(tmp, ec);
        throw std::runtime_error("cannot replace " + path.string());
    }
}
}  // namespace llmime
