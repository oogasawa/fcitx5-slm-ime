// The live conversion and Space ask for the same reading after the same text: the model is run once for both. A tiny
// model and vocabulary are written by the test (its answers mean nothing); no fcitx5 and no real model are needed.
#include "conversion/converter.h"
#include "conversion/recent-answers.h"

#include <nlohmann/json.hpp>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>

using namespace llmime::conversion;
using json = nlohmann::json;

static const char *kWeights = "recent-answers-test.safetensors";
static const char *kTokenizer = "recent-answers-test.json";

static int failures = 0;

static void check(const char *what, bool ok) {
    if (!ok) {
        std::printf("FAIL %s\n", what);
        failures++;
    }
}

static void putLittleEndian(std::ofstream &out, uint32_t n) {
    char b[4] = {static_cast<char>(n & 0xFF), static_cast<char>((n >> 8) & 0xFF), static_cast<char>((n >> 16) & 0xFF),
                 static_cast<char>((n >> 24) & 0xFF)};
    out.write(b, 4);
}

// A model with vocab 6, d_model 4, 2 heads, one layer each, d_ff 4, max_len 8, as
// data-processing/src/main/python/export_weights.py writes it.
static void writeTinyModel() {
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
    std::string text = h.dump();
    text.append((64 - (8 + text.size()) % 64) % 64, ' ');
    std::ofstream out(kWeights, std::ios::binary);
    putLittleEndian(out, static_cast<uint32_t>(text.size()));
    putLittleEndian(out, 0);
    out.write(text.data(), static_cast<std::streamsize>(text.size()));
    for (size_t i = 0; i < offset / sizeof(float); i++) {
        float f = 0.01f + 0.0001f * static_cast<float>(i % 97);
        uint32_t bits;
        std::memcpy(&bits, &f, 4);
        putLittleEndian(out, bits);
    }
    std::ofstream(kTokenizer) << R"({"[PAD]":0,"[BOS]":1,"[EOS]":2,"[UNK]":3,"[SEP]":4,"あ":5})";
}

int main() {
    writeTinyModel();
    {
        ConverterSettings settings;
        settings.weightsPath = kWeights;
        settings.tokenizerPath = kTokenizer;
        Converter converter(settings, nullptr);

        std::u32string live = converter.convert(U"あ", U"");
        check("the live conversion runs the model", converter.modelRuns() == 1);
        auto segments = converter.segmentConvert(U"あ", U"", 5);
        check("Space after the live conversion of the same reading does not run the model again",
              converter.modelRuns() == 1);
        converter.segmentCandidates(U"あ", U"", 5);
        check("nor do the candidates of the same reading", converter.modelRuns() == 1);
        check("the same answer again", converter.convert(U"あ", U"") == live);
        converter.convert(U"あ", U"あ");
        check("another text before the cursor runs the model", converter.modelRuns() == 2);
        converter.convert(U"ああ", U"");
        check("another reading runs the model", converter.modelRuns() == 3);
    }

    // The most recently used answers are kept, as many as asked for; an exception is not kept
    {
        RecentAnswers recent(2);
        auto run = [](const char32_t *a) { return [a] { return std::u32string(a); }; };
        recent.answer({1}, 1, run(U"a"));
        recent.answer({2}, 1, run(U"b"));
        recent.answer({1}, 1, run(U"x"));
        check("a kept answer is used", recent.runs() == 2 && recent.answer({1}, 1, run(U"x")) == U"a");
        recent.answer({3}, 1, run(U"c"));  // {2} is the least recently used
        check("the least recently used answer is let go", recent.answer({2}, 1, run(U"b2")) == U"b2");
        check("another reading length is another source", recent.answer({1}, 2, run(U"y")) == U"y");
        try {
            recent.answer({4}, 1, []() -> std::u32string { throw std::runtime_error("model failed"); });
        } catch (const std::runtime_error &) {
        }
        check("a failed run is not kept", recent.answer({4}, 1, run(U"d")) == U"d");
    }

    std::remove(kWeights);
    std::remove(kTokenizer);
    if (failures == 0) {
        std::printf("recent-answers-test: all passed\n");
    }
    return failures == 0 ? 0 : 1;
}
