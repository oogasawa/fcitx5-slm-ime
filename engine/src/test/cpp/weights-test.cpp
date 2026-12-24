// Tests that a damaged weights file is refused with an exception, never read past its end: a tiny model is
// written, then damaged in one place at a time. No fcitx5 and no real model are needed.
#include "model/transformer.h"
#include "model/weights.h"

#include <nlohmann/json.hpp>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <functional>
#include <string>
#include <vector>

using namespace llmime::model;
using json = nlohmann::json;

static const char *kPath = "weights-test.safetensors";

// The header and data of a model with vocab 6, d_model 4, 2 heads, one layer each, d_ff 4, max_len 8.
static json tinyHeader(size_t *dataBytes) {
    json h;
    h["__metadata__"] = {{"vocab_size", "6"}, {"d_model", "4"}, {"nhead", "2"}, {"enc_layers", "1"},
                         {"dec_layers", "1"}, {"d_ff", "4"}, {"max_len", "8"}};
    std::vector<std::pair<std::string, std::vector<int>>> tensors = {
        {"src_embed.weight", {6, 4}}, {"tgt_embed.weight", {6, 4}}, {"pos_enc.pe", {1, 8, 4}},
        {"out_proj.weight", {6, 4}}, {"out_proj.bias", {6}}};
    auto attention = [&](const std::string &p) {
        tensors.push_back({p + ".in_proj_weight", {12, 4}});
        tensors.push_back({p + ".in_proj_bias", {12}});
        tensors.push_back({p + ".out_proj.weight", {4, 4}});
        tensors.push_back({p + ".out_proj.bias", {4}});
    };
    auto layer = [&](const std::string &p, int norms) {
        tensors.push_back({p + ".linear1.weight", {4, 4}});
        tensors.push_back({p + ".linear1.bias", {4}});
        tensors.push_back({p + ".linear2.weight", {4, 4}});
        tensors.push_back({p + ".linear2.bias", {4}});
        for (int n = 1; n <= norms; n++) {
            tensors.push_back({p + ".norm" + std::to_string(n) + ".weight", {4}});
            tensors.push_back({p + ".norm" + std::to_string(n) + ".bias", {4}});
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
    *dataBytes = offset;
    return h;
}

// A number as data-processing/src/main/python/export_weights.py writes it, little-endian on any machine.
static void putLittleEndian(std::ofstream &out, uint32_t n) {
    char b[4] = {static_cast<char>(n & 0xFF), static_cast<char>((n >> 8) & 0xFF), static_cast<char>((n >> 16) & 0xFF),
                 static_cast<char>((n >> 24) & 0xFF)};
    out.write(b, 4);
}

static void putLittleEndian64(std::ofstream &out, uint64_t n) {
    putLittleEndian(out, static_cast<uint32_t>(n & 0xFFFFFFFFu));
    putLittleEndian(out, static_cast<uint32_t>(n >> 32));
}

// The n-th float of the data: all different, so that a float read with its bytes in the wrong order is told.
static float nth(size_t n) { return 0.01f + 0.0001f * static_cast<float>(n % 97); }

// The safetensors file as data-processing/src/main/python/export_weights.py writes it: the header padded with spaces
// so that the data starts at a multiple of 64 bytes (`misalign` moves the start of the data by that many bytes).
static void write(const json &header, size_t dataBytes, size_t misalign = 0) {
    std::string text = header.dump();
    text.append((64 - (8 + text.size()) % 64) % 64 + misalign, ' ');
    std::ofstream out(kPath, std::ios::binary);
    putLittleEndian64(out, text.size());
    out.write(text.data(), static_cast<std::streamsize>(text.size()));
    for (size_t i = 0; i < dataBytes / sizeof(float); i++) {
        float f = nth(i);
        uint32_t bits;
        std::memcpy(&bits, &f, 4);
        putLittleEndian(out, bits);
    }
}

static int failures = 0;

static void expect(const char *what, bool refused) {
    bool threw = false;
    try {
        Transformer model(kPath);
        auto memory = model.encode({5, 4, 5, 2});
        model.greedy(*memory, 3, 4);
    } catch (const std::exception &) {
        threw = true;
    }
    if (threw != refused) {
        std::printf("FAIL %s: %s\n", what, refused ? "was read" : "was refused");
        failures++;
    }
}

int main() {
    // SLM_IME_THREADS takes no more threads than the machine has processors
    const struct {
        const char *asked;
        unsigned processors;
        size_t want;
    } counts[] = {{nullptr, 16, 4}, {nullptr, 2, 2}, {"8", 16, 8},  {"0", 16, 1},
                  {"100000000", 16, 16}, {"3", 2, 2}, {"3", 0, 1}};
    for (const auto &c : counts) {
        size_t got = threadCount(c.asked, c.processors);
        if (got != c.want) {
            std::printf("FAIL threads for %s on %u processors: got %zu, want %zu\n", c.asked ? c.asked : "(unset)",
                        c.processors, got, c.want);
            failures++;
        }
    }

    size_t bytes;
    json good = tinyHeader(&bytes);

    write(good, bytes);
    expect("a good file", false);

    // the floats are read as they were written, on a big-endian machine as well
    {
        Weights w(kPath);
        size_t first = good["out_proj.bias"]["data_offsets"][0].get<size_t>() / sizeof(float);  // out_proj.bias
        const Tensor &bias = w.get("out_proj.bias", {6});
        for (size_t i = 0; i < 6; i++) {
            if (bias.data[i] != nth(first + i)) {
                std::printf("FAIL float %zu of out_proj.bias is %g, written %g\n", i, bias.data[i], nth(first + i));
                failures++;
                break;
            }
        }
    }

    write(good, bytes - 4);
    expect("the data cut at the end", true);

    write(good, bytes, 2);
    expect("data that is not float-aligned in memory", true);

    auto damaged = [&](const char *what, const std::function<void(json &)> &damage,
                        size_t extraBytes = 0) {
        json h = good;
        damage(h);
        write(h, bytes + extraBytes);
        expect(what, true);
    };
    damaged("a negative dimension", [](json &h) { h["src_embed.weight"]["shape"] = {-6, 4}; });
    damaged("a zero dimension", [](json &h) { h["src_embed.weight"]["shape"] = {0, 4}; });
    damaged("dimensions whose product overflows",
            [](json &h) { h["src_embed.weight"]["shape"] = {16777216, 16777216, 16777216, 16777216}; });
    damaged("an offset past the end", [](json &h) {
        h["out_proj.weight"]["data_offsets"] = {1ull << 40, (1ull << 40) + 96};
    });
    damaged("an offset that is not aligned", [](json &h) { h["out_proj.weight"]["data_offsets"] = {2, 98}; });
    damaged("offsets of another size than the shape", [](json &h) {
        h["out_proj.weight"]["data_offsets"][1] = h["out_proj.weight"]["data_offsets"][1].get<size_t>() - 4;
    });
    damaged("a dtype other than F32", [](json &h) { h["src_embed.weight"]["dtype"] = "F16"; });
    damaged("two tensors on the same bytes", [](json &h) {
        h["tgt_embed.weight"]["data_offsets"] = h["src_embed.weight"]["data_offsets"];
    });
    damaged("a gap between tensors", [](json &h) {
        // the last tensor moved 64 bytes on, into a file that is 64 bytes longer
        auto &o = h["decoder.layers.0.norm3.bias"]["data_offsets"];
        o = {o[0].get<size_t>() + 64, o[1].get<size_t>() + 64};
    }, 64);
    damaged("a tensor smaller than the model reads", [](json &h) { h["src_embed.weight"]["shape"] = {2, 4}; });
    damaged("an embedding narrower than d_model", [](json &h) { h["src_embed.weight"]["shape"] = {6, 2}; });
    damaged("a model size that is not a number", [](json &h) { h["__metadata__"]["d_model"] = "four"; });
    damaged("a model size that is not a string", [](json &h) { h["__metadata__"]["d_model"] = 4; });
    damaged("max_len larger than the position table", [](json &h) { h["__metadata__"]["max_len"] = "64"; });
    damaged("d_model not a multiple of nhead", [](json &h) { h["__metadata__"]["nhead"] = "3"; });
    damaged("a huge vocab_size", [](json &h) { h["__metadata__"]["vocab_size"] = "1099511627776"; });

    // a header length that points past the end of the file
    {
        std::ofstream out(kPath, std::ios::binary);
        putLittleEndian64(out, 0xFFFFFFFFFFFFFFF0ull);
        out.write("{}", 2);
    }
    expect("a header longer than the file", true);

    // a token out of the vocabulary and a source longer than max_len are refused when converting
    write(good, bytes);
    {
        Transformer model(kPath);
        for (const auto &ids : std::vector<std::vector<int>>{{99, 2}, {-1, 2}, std::vector<int>(20, 5)}) {
            bool threw = false;
            try {
                model.encode(ids);
            } catch (const std::exception &) {
                threw = true;
            }
            if (!threw) {
                std::printf("FAIL source of %zu ids was encoded\n", ids.size());
                failures++;
            }
        }
    }

    // how many characters before the cursor the model reads: 48 when the header does not say, else what it says
    write(good, bytes);
    if (Transformer(kPath).config().contextChars != 48) {
        std::printf("FAIL weights without context_chars do not read 48 characters\n");
        failures++;
    }
    {
        json h = good;
        h["__metadata__"]["context_chars"] = "100";
        write(h, bytes);
        if (Transformer(kPath).config().contextChars != 100) {
            std::printf("FAIL context_chars 100 was not read\n");
            failures++;
        }
    }
    damaged("a context_chars of 0", [](json &h) { h["__metadata__"]["context_chars"] = "0"; });

    std::remove(kPath);
    if (failures == 0) {
        std::printf("weights-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
