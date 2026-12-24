/**
 * @file
 * The conversion model: a character-level encoder-decoder Transformer
 * (data-processing/src/main/python/model/transformer.py), computed on the CPU with Eigen. The layers are the pre-norm
 * layers of PyTorch (norm_first=True) without a final norm, with ReLU, and without dropout. The decoder
 * computes one output position per step and keeps the keys and values of the earlier positions (as
 * data-processing/src/main/python/model/cached_decoder.py).
 */
#pragma once
#include "model/weights.h"

#include <memory>
#include <string>
#include <vector>

namespace llmime::model {

/**
 * Returns how many threads share the large products: {@code asked} (the value of SLM_IME_THREADS) up to the number
 * of processors, or else the number of processors up to 4.
 *
 * @param asked the text of SLM_IME_THREADS; {@code nullptr} when it is not set. It is read with {@code std::atoi}, so
 *        text that is not a number, zero and negative numbers all give 1.
 * @param processors the number of processors, as {@code std::thread::hardware_concurrency} returns it; 0 (unknown)
 *        is taken as 1.
 * @return the number of threads, at least 1. The calling thread is one of them.
 */
size_t threadCount(const char *asked, unsigned processors);

/**
 * The model: loads the weights once, encodes a source and decodes greedily or scores given texts. Not copyable.
 *
 * Used by the converter of the conversion directory; it uses {@link Weights} for the file. The methods other than the
 * constructor are {@code const} and keep no state of their own, so they may be called from several threads: the
 * products they share among threads are run one at a time.
 */
class Transformer {
public:
    /**
     * What the encoder made of one source: the keys and values that the cross attention of every decoder layer
     * takes from it. Made once per conversion.
     */
    struct Memory;
private:
    /** The weights and the layers; defined in the .cpp file. */
    struct Impl;
public:

    /**
     * Id of [PAD].
     *
     * Fixed by the tokenizer that the model was trained with (data-processing/src/main/python/model/tokenizer.py).
     */
    static constexpr int kPad = 0;
    /**
     * Id of [BOS], the first token fed to the decoder.
     *
     * Fixed by the tokenizer that the model was trained with (data-processing/src/main/python/model/tokenizer.py).
     */
    static constexpr int kBos = 1;
    /**
     * Id of [EOS], which ends a source and an answer.
     *
     * Fixed by the tokenizer that the model was trained with (data-processing/src/main/python/model/tokenizer.py).
     */
    static constexpr int kEos = 2;
private:
    /** The model; held by pointer so that this header does not need the Eigen headers. */
    std::unique_ptr<Impl> impl_;
public:

    /**
     * Loads the weights file and builds the layers from it.
     *
     * @param weightsPath the path of the safetensors file written by export_weights.py
     * @throws std::runtime_error when the file cannot be opened, is not a weights file, or lacks a tensor that the
     *         model needs or has it in another shape (see {@link Weights#Weights}). A header that is not valid JSON,
     *         or has no {@code __metadata__}, throws an exception of nlohmann::json instead.
     */
    explicit Transformer(const std::string &weightsPath);
    /** Destroys the model; defined in the .cpp file, where Impl is complete. */
    ~Transformer();

    /**
     * Returns the sizes of the model, from the weights file.
     *
     * @return the configuration, which lives as long as this object
     */
    const Config &config() const;

    /**
     * Runs the encoder over a source and keeps what the decoder takes from it.
     *
     * The source ids end with EOS, as the training rows do. The time grows with the length of the source,
     * and the attention with its square.
     *
     * @param srcIds the token ids of the source, each in [0, vocabSize) and not more than maxLen of them
     * @return the memory to give to {@link Transformer#greedy} and {@link Transformer#logProbabilities}
     * @throws std::out_of_range when an id is outside the vocabulary or the source is longer than maxLen
     */
    std::shared_ptr<const Memory> encode(const std::vector<int> &srcIds) const;

    /**
     * Decodes greedily: takes the most probable token at every step, from BOS.
     *
     * Stops at EOS, or when {@code maxTextLen} tokens other than {@code barId} are written (the '|' between the
     * bunsetsu are not counted), or after 2 * maxTextLen + 5 steps, or when the steps reach the model's maxLen.
     *
     * @param memory the result of {@link Transformer#encode} of this model
     * @param maxTextLen the number of tokens other than {@code barId} after which the decoding stops
     * @param barId the id of the token that separates the bunsetsu
     * @return the ids written, in order, without BOS and without the EOS that ended them; empty if the first token is
     *         EOS
     */
    std::vector<int> greedy(const Memory &memory, int maxTextLen, int barId) const;

    /**
     * Returns the log probability that the model writes each text, and EOS after it, from BOS.
     *
     * @param memory the result of {@link Transformer#encode} of this model
     * @param texts the token ids of each text, without BOS and EOS, each id in [0, vocabSize)
     * @return one value per element of {@code texts}, in order, natural logarithms and not above 0; negative infinity
     *         for a text that is too long (BOS and the text together are longer than maxLen)
     * @throws std::out_of_range when an id of a text is outside the vocabulary
     */
    std::vector<double> logProbabilities(const Memory &memory, const std::vector<std::vector<int>> &texts) const;
};
} // namespace llmime::model
