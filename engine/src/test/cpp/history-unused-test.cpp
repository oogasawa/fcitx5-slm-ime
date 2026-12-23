// A file of earlier choices (user_history.tsv) left by an older version changes nothing: the answers of the engine are
// the same as without it, and nothing is written to it. A tiny model of random weights is written by the test; its
// answers mean nothing, but they change with every change of its source, so equal answers show an equal source.
// No real model and no running fcitx5 are needed.
#include "local-conversion.h"

#include <nlohmann/json.hpp>

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <random>
#include <string>
#include <unistd.h>
#include <utility>
#include <vector>

using json = nlohmann::json;

namespace {

const char *kDirectory = "history-unused-test-data";
const char *kReading = "あいうえおかきくけこ";

int failures = 0;

void check(const char *what, bool ok) {
    if (!ok) {
        std::printf("FAIL %s\n", what);
        failures++;
    }
}

std::string contentsOf(const std::string &path) {
    std::ifstream in(path, std::ios::binary);
    return std::string(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
}

// The answers of a new engine whose data directory holds `history` as its file of earlier choices; a correction is
// reported to it at the end, and `file` gets what the file holds after that.
std::vector<json> answers(const std::string &history, std::string *file) {
    const std::string data = std::string(kDirectory) + "/data";
    std::filesystem::remove_all(data);
    std::filesystem::create_directories(data + "/slm-ime");
    const std::string path = data + "/slm-ime/user_history.tsv";
    std::ofstream(path, std::ios::binary) << history;
    setenv("XDG_DATA_HOME", data.c_str(), 1);

    std::vector<json> all;
    {
        llm_ime::LocalConversion conversion;
        const json request = {{"input", kReading}, {"context", "さしすせそ"}, {"n", 5}};
        for (const char *api : {"/api/segment-convert", "/api/segment-candidates", "/api/convert"}) {
            all.push_back(conversion.post(api, request));
        }
        all.push_back(conversion.post("/api/convert", {{"input", kReading}, {"context", "たちつてと"}}));
        conversion.post("/api/record", {{"corrections", {{{"reading", "さしすせそ"}, {"chosen", "たちつ"}}}}});
    }
    *file = contentsOf(path);
    return all;
}

void putLittleEndian(std::ofstream &out, uint32_t n) {
    char b[4] = {static_cast<char>(n & 0xFF), static_cast<char>((n >> 8) & 0xFF), static_cast<char>((n >> 16) & 0xFF),
                 static_cast<char>((n >> 24) & 0xFF)};
    out.write(b, 4);
}

// A model with one layer each, as data-processing/src/main/python/export_weights.py writes it, its weights drawn from
// a generator with a fixed seed, and its tokenizer.
void writeTinyModel() {
    const std::vector<std::string> characters = {"|", "あ", "い", "う", "え", "お", "か", "き", "く", "け", "こ",
                                                 "さ", "し", "す", "せ", "そ", "た", "ち", "つ", "て", "と"};
    json vocabulary = {{"[PAD]", 0}, {"[BOS]", 1}, {"[EOS]", 2}, {"[UNK]", 3}, {"[SEP]", 4}};
    for (size_t i = 0; i < characters.size(); i++) {
        vocabulary[characters[i]] = 5 + i;
    }
    std::ofstream(std::string(kDirectory) + "/tokenizer.json") << vocabulary.dump();

    const int vocab = static_cast<int>(characters.size()) + 5, width = 16, hidden = 32, positions = 64;
    json h;
    h["__metadata__"] = {{"vocab_size", std::to_string(vocab)}, {"d_model", std::to_string(width)}, {"nhead", "2"},
                         {"enc_layers", "1"}, {"dec_layers", "1"}, {"d_ff", std::to_string(hidden)},
                         {"max_len", std::to_string(positions)}};
    std::vector<std::pair<std::string, std::vector<int>>> tensors = {
        {"src_embed.weight", {vocab, width}}, {"tgt_embed.weight", {vocab, width}}, {"pos_enc.pe", {1, positions, width}},
        {"out_proj.weight", {vocab, width}}, {"out_proj.bias", {vocab}}};
    auto attention = [&](const std::string &p) {
        tensors.push_back({p + ".in_proj_weight", {3 * width, width}});
        tensors.push_back({p + ".in_proj_bias", {3 * width}});
        tensors.push_back({p + ".out_proj.weight", {width, width}});
        tensors.push_back({p + ".out_proj.bias", {width}});
    };
    auto layer = [&](const std::string &p, int norms) {
        tensors.push_back({p + ".linear1.weight", {hidden, width}});
        tensors.push_back({p + ".linear1.bias", {hidden}});
        tensors.push_back({p + ".linear2.weight", {width, hidden}});
        tensors.push_back({p + ".linear2.bias", {width}});
        for (int n = 1; n <= norms; n++) {
            tensors.push_back({p + ".norm" + std::to_string(n) + ".weight", {width}});
            tensors.push_back({p + ".norm" + std::to_string(n) + ".bias", {width}});
        }
    };
    attention("encoder.layers.0.self_attn");
    layer("encoder.layers.0", 2);
    attention("decoder.layers.0.self_attn");
    attention("decoder.layers.0.multihead_attn");
    layer("decoder.layers.0", 3);
    size_t offset = 0;
    for (auto &[name, shape] : tensors) {
        size_t count = 1;
        for (int d : shape) count *= static_cast<size_t>(d);
        size_t end = offset + count * sizeof(float);
        h[name] = {{"dtype", "F32"}, {"shape", shape}, {"data_offsets", {offset, end}}};
        offset = end;
    }
    std::string text = h.dump();
    text.append((64 - (8 + text.size()) % 64) % 64, ' ');
    std::ofstream out(std::string(kDirectory) + "/model.safetensors", std::ios::binary);
    putLittleEndian(out, static_cast<uint32_t>(text.size()));
    putLittleEndian(out, 0);
    out.write(text.data(), static_cast<std::streamsize>(text.size()));
    std::mt19937 generator(1);
    for (size_t i = 0; i < offset / sizeof(float); i++) {
        float f = static_cast<float>(generator() % 20001) / 10000.0f - 1.0f;
        uint32_t bits;
        std::memcpy(&bits, &f, 4);
        putLittleEndian(out, bits);
    }
}

} // namespace

int main() {
    std::filesystem::create_directories(kDirectory);
    writeTinyModel();
    setenv("SLM_IME_MODEL_DIR", kDirectory, 1);
    unsetenv("SLM_IME_HINTS");

    const std::string history = std::string(kReading) + "\tたちつてと\nあいうえお\tさしす\n";
    std::string emptyAfter, filledAfter;
    std::vector<json> without = answers("", &emptyAfter);
    std::vector<json> with = answers(history, &filledAfter);

    // the control: the answers do follow the source of the model
    check("another text before the cursor gives another answer", without[2] != without[3]);
    const char *names[] = {"segment-convert", "segment-candidates", "convert", "convert after another text"};
    for (size_t i = 0; i < without.size(); i++) {
        if (without[i] != with[i]) {
            std::printf("FAIL %s differs with the file of earlier choices: %s / %s\n", names[i],
                        without[i].dump().substr(0, 200).c_str(), with[i].dump().substr(0, 200).c_str());
            failures++;
        }
    }
    check("nothing is written into an empty file", emptyAfter.empty());
    check("nothing is added to a file with choices", filledAfter == history);

    // A user dictionary that exists but cannot be read gives no hints; the conversion works and answers as without
    // hints (the engine logs a warning)
    std::string unusedFile;
    const std::string asDirectory = std::string(kDirectory) + "/dictionary-is-a-directory";
    std::filesystem::create_directories(asDirectory);
    setenv("SLM_IME_HINTS", asDirectory.c_str(), 1);
    try {
        check("a directory in place of the dictionary: the answers are those without hints",
              answers("", &unusedFile) == without);
    } catch (const std::exception &e) {
        std::printf("FAIL a directory in place of the dictionary stops the conversion: %s\n", e.what());
        failures++;
    }
    if (::geteuid() == 0) {
        std::printf("SKIP an unreadable dictionary (root can read any file)\n");
    } else {
        const std::string locked = std::string(kDirectory) + "/dictionary-locked.tsv";
        std::ofstream(locked) << "あいうえおか\tさしすせ\n";
        std::filesystem::permissions(locked, std::filesystem::perms::none);
        setenv("SLM_IME_HINTS", locked.c_str(), 1);
        try {
            check("an unreadable dictionary: the answers are those without hints", answers("", &unusedFile) == without);
        } catch (const std::exception &e) {
            std::printf("FAIL an unreadable dictionary stops the conversion: %s\n", e.what());
            failures++;
        }
        std::filesystem::permissions(locked, std::filesystem::perms::owner_read | std::filesystem::perms::owner_write);
    }

    std::filesystem::remove_all(kDirectory);
    if (failures == 0) {
        std::printf("history-unused-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
