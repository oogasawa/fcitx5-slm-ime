#include "user-dictionary-file.h"

#include <algorithm>
#include <cstdlib>
#include <fstream>
#include <fcntl.h>
#include <set>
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
        // A TAB before a "#" marks a word whose reading starts with "#" (writeDictionary), which is no comment
        const bool marked = line.compare(0, 2, "\t#") == 0;
        std::vector<std::string> cols(1);
        for (char c : line.substr(marked ? 1 : 0)) {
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

/**
 * Makes a text fit one cell of the file: each TAB and line end becomes a space, so that it stays in its column.
 *
 * @param text the text of a cell
 * @return the text with each TAB, LF and CR replaced by a space
 */
std::string oneCell(std::string text) {
    std::replace_if(text.begin(), text.end(), [](char c) { return c == '\t' || c == '\n' || c == '\r'; }, ' ');
    return text;
}

/**
 * Has what was written to a file or a directory reach the disk (fsync).
 *
 * @param path the file or the directory
 * @return true if it was opened and synchronised; false when it cannot be opened or synchronised
 */
bool synced(const std::filesystem::path &path) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    const bool done = ::fsync(fd) == 0;
    ::close(fd);
    return done;
}

/**
 * Finds the file a path stands for: the end of its chain of symbolic links (which need not exist), or the path itself.
 *
 * A relative link is taken from the directory of the link. At most 40 links are followed, so that a loop of links
 * ends in an error. Chosen by hand; no measurement is recorded.
 *
 * @param path the path, which may be a symbolic link
 * @return the end of the chain, or {@code path} when it is no link
 * @throws std::runtime_error if the chain does not end in 40 links, or a link cannot be read
 */
std::filesystem::path linkedFile(std::filesystem::path path) {
    std::error_code ec;
    for (int links = 0; links < 40; links++) {
        if (!std::filesystem::is_symlink(path, ec)) return path;
        const std::filesystem::path to = std::filesystem::read_symlink(path, ec);
        if (ec) break;
        path = to.is_absolute() ? to : path.parent_path() / to;
    }
    throw std::runtime_error("cannot follow the link " + path.string());
}

/**
 * Tells whether a text is UTF-8 without NUL characters. A file in another encoding (Shift_JIS, UTF-16) fails this.
 *
 * @param text the bytes of the text
 * @return true if every character is well-formed and none is NUL
 */
bool isUtf8Text(const std::string &text) {
    for (size_t i = 0; i < text.size();) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        const size_t length = c == 0 ? 0 : c < 0x80 ? 1 : c >= 0xC2 && c < 0xE0 ? 2 : c >= 0xE0 && c < 0xF0 ? 3
                              : c >= 0xF0 && c < 0xF5 ? 4 : 0;
        if (length == 0 || i + length > text.size()) return false;
        for (size_t k = 1; k < length; k++) {
            if ((static_cast<unsigned char>(text[i + k]) & 0xC0) != 0x80) return false;
        }
        i += length;
    }
    return true;
}
}  // namespace

size_t addMissing(std::vector<DictionaryEntry> &into, const std::vector<DictionaryEntry> &chosen) {
    std::set<std::pair<std::string, std::string>> have;
    for (const DictionaryEntry &e : into) have.emplace(e.reading, e.word);
    size_t added = 0;
    for (const DictionaryEntry &e : chosen) {
        if (have.emplace(e.reading, e.word).second) {
            into.push_back(e);
            ++added;
        }
    }
    return added;
}

std::vector<std::string> fieldsOf(const std::vector<DictionaryEntry> &all) {
    std::set<std::string> fields;
    for (const DictionaryEntry &e : all) if (!e.field.empty()) fields.insert(e.field);
    return {fields.begin(), fields.end()};
}

std::vector<DictionaryEntry> filterDictionary(const std::vector<DictionaryEntry> &all, const std::string &field,
                                              const std::string &readingPrefix) {
    std::vector<DictionaryEntry> out;
    for (const DictionaryEntry &e : all) {
        if (!field.empty() && e.field != field) continue;
        if (!readingPrefix.empty() && e.reading.compare(0, readingPrefix.size(), readingPrefix) != 0) continue;
        out.push_back(e);
    }
    return out;
}

std::filesystem::path hardWordsPath() {
    const char *env = std::getenv("SLM_IME_HARD_WORDS");
    if (env && *env) return env;
    return "/usr/share/slm-ime/hard_words.tsv";
}

std::vector<DictionaryEntry> readWordList(const std::filesystem::path &path, size_t &skipped) {
    if (!std::filesystem::exists(path)) throw std::runtime_error("cannot read " + path.string());
    const std::string mark = "\xEF\xBB\xBF";
    std::vector<std::string> others;
    std::vector<DictionaryEntry> out;
    skipped = 0;
    for (DictionaryEntry &e : readDictionary(path, &others)) {
        if (out.empty() && e.reading.compare(0, mark.size(), mark) == 0) {
            e.reading.erase(0, mark.size());
            if (e.reading[0] == '#') continue;
        }
        const bool readable = !e.reading.empty() && isUtf8Text(e.reading + e.word + e.kind + e.field);
        if (!readable || e.kind == "抑制単語") {
            ++skipped;
        } else {
            out.push_back(std::move(e));
        }
    }
    for (const std::string &line : others) {
        if (line[0] != '#' && line.compare(0, mark.size() + 1, mark + "#") != 0 && line != mark) ++skipped;
    }
    return out;
}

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
    // A link stays: the file it points to is the one replaced
    const std::filesystem::path file = linkedFile(path);
    std::filesystem::path tmp = file;
    tmp += ".tmp" + std::to_string(::getpid());
    {
        std::ofstream out(tmp, std::ios::trunc);
        if (!out) throw std::runtime_error("cannot write " + tmp.string());
        fs::permissions(tmp, fs::perms::owner_read | fs::perms::owner_write, ec);
        for (const std::string &line : others) out << line << '\n';
        for (const DictionaryEntry &e : entries) {
            if (!e.reading.empty() && e.reading[0] == '#') out << '\t';
            out << oneCell(e.reading) << '\t' << oneCell(e.word);
            if (!e.kind.empty() || !e.field.empty()) out << '\t' << oneCell(e.kind);
            if (!e.field.empty()) out << '\t' << oneCell(e.field);
            out << '\n';
        }
        out.flush();
        if (!out) throw std::runtime_error("cannot write " + tmp.string());
    }
    // The words are on the disk before the file takes the old one's place, so that a power cut leaves one of the two
    if (!synced(tmp)) {
        std::filesystem::remove(tmp, ec);
        throw std::runtime_error("cannot write " + tmp.string());
    }
    std::filesystem::rename(tmp, file, ec);
    if (ec) {
        std::filesystem::remove(tmp, ec);
        throw std::runtime_error("cannot replace " + path.string());
    }
    // The new name too; the file is replaced already, so a directory that cannot be synced is no failure to save
    synced(file.has_parent_path() ? file.parent_path() : std::filesystem::path("."));
}
}  // namespace llmime
