// Types readings and shows what the engine makes of the keys: every input line is a reading, every output line the
// reading, the keys and the reading made from the keys. A reading with a character that no key gives is left out.
// usage: keystroke-reading <directory of the word lists, or - for none> <hepburn|kunrei> < readings
#include "romaji.h"

#include <iostream>
#include <map>

using namespace llmime;

int main(int argc, char **argv) {
    if (argc < 3) {
        std::cerr << "usage: keystroke-reading <words directory or -> <hepburn|kunrei> < readings\n";
        return 2;
    }
#ifndef WITHOUT_WORDS
    if (std::string(argv[1]) != "-") {
        const std::string dir = argv[1];
        if (!englishWords().load(dir + "/english-words.txt") || !englishWords().load(dir + "/computing-words.txt")) {
            std::cerr << "cannot read the words in " << dir << "\n";
            return 2;
        }
    }
#endif
    std::map<std::string, std::string> keys;
    for (const auto &[romaji, kana] : romajiTable) {
        keys.emplace(kana, romaji); // the first spelling of the table
    }
    if (std::string(argv[2]) == "hepburn") {
        for (const auto &[kana, romaji] : std::map<std::string, std::string>{
                 {"し", "shi"}, {"ち", "chi"}, {"つ", "tsu"}, {"ふ", "fu"}, {"じ", "ji"}}) {
            keys[kana] = romaji;
        }
    } else {
        for (const auto &[kana, romaji] : std::map<std::string, std::string>{
                 {"し", "si"}, {"ち", "ti"}, {"つ", "tu"}, {"ふ", "hu"}, {"じ", "zi"}, {"しゃ", "sya"}, {"しゅ", "syu"},
                 {"しょ", "syo"}, {"ちゃ", "tya"}, {"ちゅ", "tyu"}, {"ちょ", "tyo"}, {"じゃ", "zya"}, {"じゅ", "zyu"},
                 {"じょ", "zyo"}}) {
            keys[kana] = romaji;
        }
    }
    keys["ん"] = "nn";
    keys["っ"] = "xtu";
    std::string line;
    while (std::getline(std::cin, line)) {
        std::string typed;
        bool ok = true;
        for (size_t i = 0; i < line.size() && ok;) {
            bool found = false;
            for (size_t length : {size_t(6), size_t(3)}) {
                auto at = i + length <= line.size() ? keys.find(line.substr(i, length)) : keys.end();
                if (at == keys.end()) {
                    continue;
                }
                std::string spelling = at->second;
                const auto next = [&] {
                    for (size_t n : {size_t(6), size_t(3)}) {
                        auto k = i + length + n <= line.size() ? keys.find(line.substr(i + length, n)) : keys.end();
                        if (k != keys.end()) {
                            return k->second[0];
                        }
                    }
                    return i + length < line.size() ? line[i + length] : '\0';
                }();
                if (at->first == "っ" && isDoubledConsonant(next) && next != 'x' &&
                    static_cast<unsigned char>(line[i + length]) >= 0x80) {
                    spelling = std::string(1, next);
                } else if (at->first == "ん" && next >= 'a' && next <= 'z' && next != 'n' && next != 'y' &&
                           next != 'a' && next != 'i' && next != 'u' && next != 'e' && next != 'o') {
                    spelling = "n";
                }
                typed += spelling;
                i += length;
                found = true;
                break;
            }
            if (!found) {
                ok = static_cast<unsigned char>(line[i]) < 0x80 && line[i] != '\t';
                typed += line[i++];
            }
        }
        if (ok) {
#ifdef WITHOUT_WORDS
            std::cout << line << "\t" << typed << "\t" << romajiToHiragana(typed) << "\n";
#else
            std::cout << line << "\t" << typed << "\t" << romajiToHiragana(typed, true) << "\n";
#endif
        }
    }
    return 0;
}
