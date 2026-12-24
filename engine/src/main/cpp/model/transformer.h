#pragma once
// The conversion model: a character-level encoder-decoder Transformer
// (data-processing/src/main/python/model/transformer.py), computed on the CPU with Eigen. The layers are the pre-norm
// layers of PyTorch (norm_first=True) without a final norm, with ReLU, and without dropout. The decoder
// computes one output position per step and keeps the keys and values of the earlier positions (as
// data-processing/src/main/python/model/cached_decoder.py).
#include "model/weights.h"

#include <memory>
#include <string>
#include <vector>

namespace llmime::model {

// How many threads share the large products: `asked` (the value of SLM_IME_THREADS; null when not set) up to the
// number of processors, or else the number of processors up to 4.
size_t threadCount(const char *asked, unsigned processors);

// The model: loads the weights once, encodes a source and decodes greedily or scores given texts. Not copyable.
class Transformer {
public:
    // What the encoder made of one source: the keys and values that the cross attention of every decoder layer
    // takes from it. Made once per conversion.
    struct Memory;
private:
    struct Impl;
public:

    // Id of [PAD].
    static constexpr int kPad = 0;
    // Id of [BOS], the first token fed to the decoder.
    static constexpr int kBos = 1;
    // Id of [EOS], which ends a source and an answer.
    static constexpr int kEos = 2;
private:
    std::unique_ptr<Impl> impl_;
public:

    // Loads the weights file; throws std::runtime_error when it cannot be read (see Weights).
    explicit Transformer(const std::string &weightsPath);
    // Defined in the .cpp file, where Impl is complete.
    ~Transformer();

    // The sizes of the model, from the weights file.
    const Config &config() const;

    // The source ids end with EOS, as the training rows do.
    std::shared_ptr<const Memory> encode(const std::vector<int> &srcIds) const;

    // Greedy decoding. Stops at EOS, or when `maxTextLen` tokens other than `barId` are written (the '|' between
    // the bunsetsu are not counted), or after 2 * maxTextLen + 5 steps, or when the steps reach the model's maxLen.
    std::vector<int> greedy(const Memory &memory, int maxTextLen, int barId) const;

    // The log probability that the model writes each text, and EOS after it, from BOS.
    std::vector<double> logProbabilities(const Memory &memory, const std::vector<std::vector<int>> &texts) const;
};
} // namespace llmime::model
