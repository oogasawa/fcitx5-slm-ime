#include "model/weights.h"

#include <nlohmann/json.hpp>

#include <algorithm>
#include <bit>
#include <cstdint>
#include <cstring>
#include <limits>
#include <fcntl.h>
#include <stdexcept>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace llmime::model {

namespace {
/**
 * The largest size that the header may give for a dimension of a tensor or for a model size (2^24 = 16,777,216).
 *
 * No dimension of the model is larger than this; larger numbers in a header are damage. A smaller limit would refuse
 * a larger model; a larger one lets a damaged header ask for more memory before it is found out. Chosen by hand; no
 * measurement is recorded.
 */
constexpr int kLargestDimension = 1 << 24;
/**
 * Whether the bytes of every float must be turned: true on a big-endian machine.
 *
 * The numbers of the file are little-endian, whatever machine wrote it.
 */
constexpr bool kTurnBytes = std::endian::native == std::endian::big;

/**
 * Returns a size of the header as an {@code int}.
 *
 * @param value the JSON number; it must be positive and not above {@code kLargestDimension}
 * @param what the name of the size, put in the message of the exception
 * @return the size
 * @throws std::runtime_error when the size is not in the range
 * @throws nlohmann::json::type_error when {@code value} is not a number
 */
int dimension(const nlohmann::json &value, const char *what) {
    long long n = value.get<long long>();
    if (n <= 0 || n > kLargestDimension) {
        throw std::runtime_error(std::string("the weights have a wrong ") + what);
    }
    return static_cast<int>(n);
}

/**
 * Returns a model size of __metadata__, which safetensors keeps as a string.
 *
 * @param metadata the {@code __metadata__} object of the header
 * @param key the name of the size, such as {@code d_model}
 * @return the size, as {@link dimension} accepts it
 * @throws std::runtime_error when the key is missing, its value is not a string, or the string is not a whole number
 *         (a number followed by other characters is refused, a leading space is allowed), or the number is out of range
 */
int metadataDimension(const nlohmann::json &metadata, const char *key) {
    if (!metadata.contains(key) || !metadata.at(key).is_string()) {
        throw std::runtime_error(std::string("the weights have no ") + key);
    }
    const std::string text = metadata.at(key).get<std::string>();
    size_t used = 0;
    long long n = 0;
    try {
        n = std::stoll(text, &used);
    } catch (const std::exception &) {
        used = 0;
    }
    if (used == 0 || used != text.size()) {
        throw std::runtime_error(std::string("the weights have a wrong ") + key);
    }
    return dimension(nlohmann::json(n), key);
}

/**
 * Returns the 8 bytes at {@code p} as a little-endian number.
 *
 * @param p the first of 8 readable bytes; it needs no alignment
 * @return the number
 */
uint64_t littleEndian64(const char *p) {
    const auto *b = reinterpret_cast<const unsigned char *>(p);
    uint64_t n = 0;
    for (int i = 7; i >= 0; i--) {
        n = n << 8 | b[i];
    }
    return n;
}

/**
 * Reverses the bytes of every float of a tensor in place, from little-endian to the order of this machine.
 *
 * @param data the first float; the memory must be writable and aligned for a 32-bit integer
 * @param count the number of floats
 */
void turnBytes(float *data, size_t count) {
    auto *words = reinterpret_cast<uint32_t *>(data);
    for (size_t i = 0; i < count; i++) {
        uint32_t w = words[i];
        words[i] = (w >> 24) | ((w >> 8) & 0xFF00u) | ((w << 8) & 0xFF0000u) | (w << 24);
    }
}
} // namespace

Weights::Weights(const std::string &path) {
    // read() may throw after it has mapped the file; the destructor does not run for a constructor that throws
    try {
        read(path);
    } catch (...) {
        if (mapped_ != nullptr) {
            munmap(mapped_, mappedSize_);
        }
        throw;
    }
}

Weights::~Weights() {
    if (mapped_ != nullptr) {
        munmap(mapped_, mappedSize_);
    }
}

const Tensor &Weights::get(const std::string &name, const std::vector<int> &shape) const {
    auto it = tensors_.find(name);
    if (it == tensors_.end()) {
        throw std::runtime_error("the weights have no tensor " + name);
    }
    if (it->second.shape != shape) {
        throw std::runtime_error("the tensor " + name + " of the weights has another shape");
    }
    return it->second;
}

void Weights::read(const std::string &path) {
    int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        throw std::runtime_error("cannot open the weights " + path);
    }
    struct stat st {};
    if (fstat(fd, &st) != 0 || st.st_size < 8) {
        close(fd);
        throw std::runtime_error("not a weights file: " + path);
    }
    mappedSize_ = static_cast<size_t>(st.st_size);
    // Written only on a big-endian machine, where the pages then become this process's own
    mapped_ = mmap(nullptr, mappedSize_, kTurnBytes ? PROT_READ | PROT_WRITE : PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (mapped_ == MAP_FAILED) {
        mapped_ = nullptr;
        throw std::runtime_error("cannot map the weights " + path);
    }
    const char *bytes = static_cast<const char *>(mapped_);
    uint64_t headerLen = littleEndian64(bytes);
    if (headerLen > mappedSize_ - 8) {
        throw std::runtime_error("the header of the weights is cut: " + path);
    }
    auto header = nlohmann::json::parse(bytes + 8, bytes + 8 + headerLen);
    const auto &c = header.at("__metadata__");
    config_.vocabSize = metadataDimension(c, "vocab_size");
    config_.dModel = metadataDimension(c, "d_model");
    config_.nhead = metadataDimension(c, "nhead");
    config_.encLayers = metadataDimension(c, "enc_layers");
    config_.decLayers = metadataDimension(c, "dec_layers");
    config_.dFf = metadataDimension(c, "d_ff");
    config_.maxLen = metadataDimension(c, "max_len");
    if (c.contains("context_chars")) {
        config_.contextChars = metadataDimension(c, "context_chars");
    }
    if (config_.dModel % config_.nhead != 0) {
        throw std::runtime_error("the weights have a d_model that is not a multiple of nhead");
    }

    const char *data = bytes + 8 + headerLen;
    size_t dataSize = mappedSize_ - 8 - headerLen;
    // The place of each tensor in the data, to tell a gap or an overlap
    std::vector<std::pair<unsigned long long, unsigned long long>> spans;
    for (const auto &[name, t] : header.items()) {
        if (name == "__metadata__") {
            continue;
        }
        if (t.at("dtype").get<std::string>() != "F32") {
            throw std::runtime_error("a tensor of the weights is not F32: " + name);
        }
        Tensor tensor;
        size_t count = 1;
        for (const auto &dim : t.at("shape")) {
            int n = dimension(dim, "shape");
            tensor.shape.push_back(n);
            if (count > std::numeric_limits<size_t>::max() / sizeof(float) / static_cast<size_t>(n)) {
                throw std::runtime_error("a tensor of the weights is too large");
            }
            count *= static_cast<size_t>(n);
        }
        const auto &offsets = t.at("data_offsets");
        if (!offsets.is_array() || offsets.size() != 2) {
            throw std::runtime_error("a tensor of the weights has wrong data_offsets: " + name);
        }
        unsigned long long begin = offsets.at(0).get<unsigned long long>();
        unsigned long long end = offsets.at(1).get<unsigned long long>();
        // The data must be inside the file and float-aligned in memory (export_weights.py aligns the data to 64 bytes;
        // the mapping starts on a page), and have the size of the shape
        if (begin > dataSize || end < begin || end > dataSize || (end - begin) / sizeof(float) != count ||
            (end - begin) % sizeof(float) != 0 ||
            reinterpret_cast<std::uintptr_t>(data + begin) % alignof(float) != 0) {
            throw std::runtime_error("a tensor of the weights is cut: " + name);
        }
        spans.emplace_back(begin, end);
        tensor.data = reinterpret_cast<const float *>(data + begin);
        tensors_.emplace(name, std::move(tensor));
    }
    // The tensors follow each other from the start of the data, without a gap or an overlap
    std::sort(spans.begin(), spans.end());
    unsigned long long next = 0;
    for (const auto &[begin, end] : spans) {
        if (begin != next) {
            throw std::runtime_error("the tensors of the weights have a gap or an overlap");
        }
        next = end;
    }
    if constexpr (kTurnBytes) {
        for (auto &[name, tensor] : tensors_) {
            size_t count = 1;
            for (int n : tensor.shape) {
                count *= static_cast<size_t>(n);
            }
            turnBytes(const_cast<float *>(tensor.data), count);
        }
    }
}
} // namespace llmime::model
