/**
 * @file
 * The weights of the conversion model, read from the safetensors file (model.safetensors) that
 * data-processing/src/main/python/export_weights.py writes. The file is mapped into memory, so the weights are shared
 * between the processes that read the same file and are not copied. Its numbers are little-endian; on a big-endian
 * machine the mapping is private and the bytes of every float are turned there.
 */
#pragma once
#include <cstddef>
#include <map>
#include <string>
#include <vector>

namespace llmime::model {

/**
 * What is needed to build the model, from the __metadata__ of the file header.
 *
 * Every size is read from the header as a positive number; {@link Weights} refuses a file in which one is missing,
 * is not a whole number, or is not between 1 and 2^24, except {@code contextChars}, which may be missing.
 */
struct Config {
    /** The number of tokens of the vocabulary (rows of the embedding tables). */
    int vocabSize = 0;
    /** The width of the vectors of the model (d_model); a multiple of {@code nhead}. */
    int dModel = 0;
    /** The number of attention heads. */
    int nhead = 0;
    /** The number of layers of the encoder. */
    int encLayers = 0;
    /** The number of layers of the decoder. */
    int decLayers = 0;
    /** The width of the hidden layer of the feed-forward part of a layer (dim_feedforward). */
    int dFf = 0;
    /** The number of positions of the position table: the most tokens that the encoder or the decoder takes. */
    int maxLen = 0;
    /**
     * How many characters before the cursor the model was trained to read (48 when the header does not say).
     *
     * The default 48 is for a file whose header has no {@code context_chars}. Chosen by hand; no measurement is
     * recorded.
     */
    int contextChars = 48;
};

/** One tensor of the file: its shape and its float32 data, row-major as in PyTorch. */
struct Tensor {
    /** The size of each dimension, all positive; empty for a scalar. */
    std::vector<int> shape;
    /** The first float, inside the mapped file; valid as long as the owning {@link Weights} lives. */
    const float *data = nullptr;
    /**
     * Returns the size of the second dimension.
     *
     * @return the size; 1 for a tensor of one dimension or none (a vector is one column)
     */
    int cols() const { return shape.size() < 2 ? 1 : shape[1]; }
    /**
     * Returns the size of the first dimension.
     *
     * @return the size; 0 for a tensor without a shape
     */
    int rows() const { return shape.empty() ? 0 : shape[0]; }
};

/**
 * The weights file mapped into memory, with its header and the tensors found by name. It cannot be copied.
 *
 * Used by {@link Transformer}. The object is not changed after the constructor, so several threads may read it.
 */
class Weights {
    /** The sizes read from the header. */
    Config config_;
    /** The tensors of the file by name, pointing into the mapping. */
    std::map<std::string, Tensor> tensors_;
    /** The start of the mapping; {@code nullptr} when there is none. */
    void *mapped_ = nullptr;
    /** The size of the mapping in bytes. */
    size_t mappedSize_ = 0;
public:
    /**
     * Maps the file and reads its header.
     *
     * The tensors must all be float32 and follow each other from the start of the data, without a gap or an overlap,
     * each with the size its shape gives; a file for which this fails is damaged. Nothing is copied, except that on a
     * big-endian machine the bytes of every float are turned in the private mapping.
     *
     * @param path the path of the safetensors file
     * @throws std::runtime_error when the file cannot be opened or mapped, is shorter than 8 bytes, has a header that
     *         is cut, a size outside 1 to 2^24, a tensor that is not F32 or is cut, a gap or an overlap between
     *         tensors, or a d_model that is not a multiple of nhead. A header that is not valid JSON, or lacks
     *         {@code __metadata__} or a field of a tensor, throws an exception of nlohmann::json (not a
     *         {@code std::runtime_error}) instead.
     */
    explicit Weights(const std::string &path);
    /** Unmaps the file; the pointers of all tensors become invalid. */
    ~Weights();
    Weights(const Weights &) = delete;

    /**
     * Returns the model sizes read from the __metadata__ of the file header.
     *
     * @return the configuration, which lives as long as this object
     */
    const Config &config() const { return config_; }
    /**
     * Returns the tensor of that name, which must have the given shape.
     *
     * The callers give the shape the model needs, so that a damaged file cannot make them read past the data of a
     * tensor.
     *
     * @param name the name of the tensor in the file, such as {@code src_embed.weight}
     * @param shape the shape the caller reads the tensor in
     * @return the tensor, which lives as long as this object
     * @throws std::runtime_error when there is no tensor of that name or its shape is another
     */
    const Tensor &get(const std::string &name, const std::vector<int> &shape) const;
    Weights &operator=(const Weights &) = delete;
private:
    /**
     * Maps the file and fills {@code config_} and {@code tensors_}; the work of the constructor.
     *
     * @param path the path of the safetensors file
     * @throws std::runtime_error as the constructor does
     */
    void read(const std::string &path);
};
} // namespace llmime::model
