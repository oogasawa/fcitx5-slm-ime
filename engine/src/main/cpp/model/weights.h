#pragma once
// The weights of the conversion model, read from the safetensors file (model.safetensors) that
// data-processing/src/main/python/export_weights.py writes. The file is mapped into memory, so the weights are shared
// between the processes that read the same file and are not copied. Its numbers are little-endian; on a big-endian
// machine the mapping is private and the bytes of every float are turned there.
#include <cstddef>
#include <map>
#include <string>
#include <vector>

namespace llmime::model {

// What is needed to build the model, from the __metadata__ of the file header.
struct Config {
    int vocabSize = 0;
    int dModel = 0;
    int nhead = 0;
    int encLayers = 0;
    int decLayers = 0;
    int dFf = 0;
    int maxLen = 0;
    // How many characters before the cursor the model was trained to read (48 when the header does not say).
    int contextChars = 48;
};

// One tensor of the file: its shape and its float32 data, row-major as in PyTorch.
struct Tensor {
    std::vector<int> shape;
    const float *data = nullptr;
    // The size of the second dimension; 1 for a tensor of one dimension or none (a vector is one column).
    int cols() const { return shape.size() < 2 ? 1 : shape[1]; }
    // The size of the first dimension; 0 for a tensor without a shape.
    int rows() const { return shape.empty() ? 0 : shape[0]; }
};

// The weights file mapped into memory, with its header and the tensors found by name. It cannot be copied.
class Weights {
    Config config_;
    std::map<std::string, Tensor> tensors_;
    void *mapped_ = nullptr;
    size_t mappedSize_ = 0;
public:
    // Maps the file; throws std::runtime_error when it cannot be read or is not a weights file.
    explicit Weights(const std::string &path);
    // Unmaps the file.
    ~Weights();
    Weights(const Weights &) = delete;

    // The model sizes read from the __metadata__ of the file header.
    const Config &config() const { return config_; }
    // The tensor of that name, which must have the given shape; throws std::runtime_error when there is none or
    // its shape is another. The callers give the shape the model needs, so that a damaged file cannot make them
    // read past the data of a tensor.
    const Tensor &get(const std::string &name, const std::vector<int> &shape) const;
    Weights &operator=(const Weights &) = delete;
private:
    void read(const std::string &path);
};
} // namespace llmime::model
