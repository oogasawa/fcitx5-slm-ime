#include "model/transformer.h"

#include <Eigen/Dense>

#include <algorithm>
#include <cmath>
#include <condition_variable>
#include <cstdlib>
#include <exception>
#include <functional>
#include <mutex>
#include <stdexcept>
#include <thread>
#include <utility>

namespace llmime::model {

namespace {

/** A matrix of floats stored row by row, as the weights are in the file. */
using RowMat = Eigen::Matrix<float, Eigen::Dynamic, Eigen::Dynamic, Eigen::RowMajor>;
/** A read-only matrix over the floats of the weights file; nothing is copied. */
using ConstMat = Eigen::Map<const RowMat>;
/** A read-only row vector over the floats of the weights file; nothing is copied. */
using ConstRow = Eigen::Map<const Eigen::RowVectorXf>;

/**
 * The number added to the variance before the square root in a layer normalization (1e-5).
 *
 * It is the default of {@code nn.LayerNorm} in PyTorch, which transformer.py leaves unchanged in its
 * {@code nn.TransformerEncoderLayer} and {@code nn.TransformerDecoderLayer}; the value must be the same as in
 * training. Chosen by hand; no measurement is recorded.
 */
constexpr float kLayerNormEps = 1e-5f;

} // namespace

// Documented in the header.
size_t threadCount(const char *asked, unsigned processors) {
    size_t n = std::min<size_t>(4, std::max(1u, processors));
    if (asked != nullptr) {
        // No more than the processors: a thread beyond them does no work, and too many cannot be created at all
        n = std::min<size_t>(std::max(1, std::atoi(asked)), std::max(1u, processors));
    }
    return n;
}

namespace {

/**
 * A few threads that share the columns of the large products. They sleep while there is nothing to do.
 *
 * The number is SLM_IME_THREADS (up to the number of processors), or the number of processors up to 4 (see
 * {@link threadCount}): more threads only fight for the memory bandwidth (8 were slower than 4 on a 16-core machine).
 * There is one pool for the process, made at the first use by {@link Pool#instance}, and it is used from
 * {@link Linear#apply}. The calling thread works too, so the pool has one thread fewer than its size. Only one
 * {@link Pool#run} works at a time; the others wait.
 */
class Pool {
    /** The threads other than the caller's; they run {@code loop} until the pool is destroyed. */
    std::vector<std::thread> workers_;
    /** Held by a {@code run} from its start to its end, so that one product is shared at a time. */
    std::mutex runMutex_;
    /** Guards the fields below, except {@code workers_}. */
    std::mutex mutex_;
    /** Signalled when a new run starts or the pool stops. */
    std::condition_variable wake_;
    /** Signalled when the last part of a run has ended. */
    std::condition_variable done_;
    /** The number of parts of the current run. */
    size_t count_ = 0;
    /** The number of the next part to take. */
    size_t next_ = 0;
    /** The number of parts not yet ended. */
    size_t pending_ = 0;
    /** Increased at every run, so that a worker can tell a new run from the one it has already worked on. */
    unsigned long generation_ = 0;
    /** Set by the destructor to tell the workers to return. */
    bool stopping_ = false;
    /** Starts the threads other than the caller's; private, use {@link Pool#instance}. */
    Pool() {
        const size_t n = threadCount(std::getenv("SLM_IME_THREADS"), std::thread::hardware_concurrency());
        for (size_t i = 1; i < n; i++) {
            workers_.emplace_back([this] { loop(); });
        }
    }

    // At the exit of the program: the workers are woken, told to stop and waited for.
    ~Pool() {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            stopping_ = true;
        }
        wake_.notify_all();
        for (auto &w : workers_) {
            w.join();
        }
    }
public:
    /**
     * Returns the one pool of the process, made on the first call.
     *
     * @return the pool; it lives until the exit of the program
     */
    static Pool &instance() {
        static Pool pool;
        return pool;
    }

    /**
     * Calls {@code task(i)} for i in [0, count), on the workers and on the calling thread, and returns when all are
     * done.
     *
     * With one part, or with no worker, the parts are called one after another on the calling thread.
     *
     * @param count the number of parts
     * @param task the work of one part; the calls must not touch the same memory, and {@code task} must outlive this
 *        call
     * @throws std::exception the first exception that a part threw, on whichever thread, after the other parts have
     *         ended (the others are dropped)
     */
    void run(size_t count, const std::function<void(size_t)> &task) {
        if (count <= 1 || workers_.empty()) {
            for (size_t i = 0; i < count; i++) {
                task(i);
            }
            return;
        }
        std::unique_lock<std::mutex> runLock(runMutex_);  // one product at a time
        {
            std::lock_guard<std::mutex> lock(mutex_);
            task_ = &task;
            count_ = count;
            next_ = 0;
            pending_ = count;
            generation_++;
        }
        wake_.notify_all();
        work();
        std::unique_lock<std::mutex> lock(mutex_);
        done_.wait(lock, [this] { return pending_ == 0; });
        task_ = nullptr;
        if (error_) {
            std::exception_ptr error = std::exchange(error_, nullptr);
            lock.unlock();
            std::rethrow_exception(error);
        }
    }

    /**
     * Returns the number of threads that work on a run, the calling thread included.
     *
     * @return at least 1
     */
    size_t size() const { return workers_.size() + 1; }
private:

    /** Waits for a new run, works on its parts, and returns when the pool stops; the body of a worker thread. */
    void loop() {
        unsigned long seen = 0;
        for (;;) {
            {
                std::unique_lock<std::mutex> lock(mutex_);
                wake_.wait(lock, [&] { return stopping_ || generation_ != seen; });
                if (stopping_) {
                    return;
                }
                seen = generation_;
            }
            work();
        }
    }
    /** The task of the current run; {@code nullptr} between runs. Guarded by {@code mutex_}. */
    const std::function<void(size_t)> *task_ = nullptr;
    /** The exception of the first part that failed, guarded by {@code mutex_}. */
    std::exception_ptr error_;

    /** Takes the parts of the current run one by one until none is left; a part's exception goes to {@code error_}. */
    void work() {
        for (;;) {
            size_t i;
            const std::function<void(size_t)> *task;
            {
                std::lock_guard<std::mutex> lock(mutex_);
                if (task_ == nullptr || next_ >= count_) {
                    return;
                }
                i = next_++;
                task = task_;
            }
            std::exception_ptr error;
            try {
                (*task)(i);
            } catch (...) {
                error = std::current_exception();
            }
            std::lock_guard<std::mutex> lock(mutex_);
            if (error && !error_) {
                error_ = error;
            }
            if (--pending_ == 0) {
                done_.notify_one();
            }
        }
    }
};

/**
 * The fewest output columns of a product that is shared among the threads (256).
 *
 * Products with fewer output columns than this are not shared out: the threads would cost more than they save. A
 * larger value leaves more products on one thread; a smaller one makes the threads wait for each other on small
 * products. Chosen by hand; no measurement is recorded.
 */
constexpr int kSmallestShared = 256;

/** nn.Linear: y = x W^T + b, W of (out, in). The weights are read from the mapped file, not copied. */
struct Linear {
    /** The weight matrix, {@code out} rows of {@code in} floats. */
    const float *w = nullptr;
    /** The bias, {@code out} floats. */
    const float *b = nullptr;
    /** The number of output columns. */
    int out = 0;
    /** The number of input columns. */
    int in = 0;

    /** Makes an empty layer, to be assigned later. */
    Linear() = default;
    /**
     * Takes the weight and bias of a layer by name.
     *
     * @param weights the file
     * @param name the name of the layer; {@code name.weight} and {@code name.bias} are read
     * @param outRows the number of output columns
     * @param inCols the number of input columns
     * @throws std::runtime_error when a tensor is missing or has another shape
     */
    Linear(const Weights &weights, const std::string &name, int outRows, int inCols)
        : w(weights.get(name + ".weight", {outRows, inCols}).data),
          b(weights.get(name + ".bias", {outRows}).data),
          out(outRows),
          in(inCols) {}
    /**
     * Takes a slice of the rows of a packed projection (the q, k and v of in_proj_weight).
     *
     * @param weight the first float of the slice, {@code outRows} rows of {@code inCols} floats
     * @param bias the first of {@code outRows} floats
     * @param outRows the number of output columns
     * @param inCols the number of input columns
     */
    Linear(const float *weight, const float *bias, int outRows, int inCols)
        : w(weight), b(bias), out(outRows), in(inCols) {}

    /**
     * Computes the layer for every row of {@code x}; the columns of the result are shared among the threads of the pool
     * when there are at least {@code kSmallestShared} of them.
     *
     * @param x the input, with {@code in} columns
     * @return the output, with {@code out} columns and as many rows as {@code x}
     */
    RowMat apply(const RowMat &x) const {
        RowMat y(x.rows(), out);
        Pool &pool = Pool::instance();
        size_t parts = out < kSmallestShared ? 1 : std::min<size_t>(pool.size(), static_cast<size_t>(out) / 64);
        int chunk = static_cast<int>((out + parts - 1) / parts);
        pool.run(parts, [&](size_t p) {
            int start = static_cast<int>(p) * chunk;
            int n = std::min(chunk, out - start);
            if (n <= 0) {
                return;
            }
            y.middleCols(start, n).noalias() = x * ConstMat(w + static_cast<size_t>(start) * in, n, in).transpose();
            y.middleCols(start, n).rowwise() += ConstRow(b + start, n);
        });
        return y;
    }
};

/** nn.LayerNorm over the last dimension, with the gain and the bias of the file. */
struct LayerNorm {
    /** The gain, {@code d} floats. */
    const float *g = nullptr;
    /** The bias, {@code d} floats. */
    const float *b = nullptr;
    /** The width of a row. */
    int d = 0;

    /** Makes an empty layer, to be assigned later. */
    LayerNorm() = default;
    /**
     * Takes the gain and bias of a layer by name.
     *
     * @param weights the file
     * @param name the name of the layer; {@code name.weight} and {@code name.bias} are read
     * @param width the width of a row
     * @throws std::runtime_error when a tensor is missing or has another shape
     */
    LayerNorm(const Weights &weights, const std::string &name, int width)
        : g(weights.get(name + ".weight", {width}).data), b(weights.get(name + ".bias", {width}).data), d(width) {}
    /**
     * Normalizes every row of {@code x} to mean 0 and variance 1, then applies the gain and the bias.
     *
     * @param x the input, with {@code d} columns
     * @return the output, of the same size as {@code x}
     */
    RowMat apply(const RowMat &x) const {
        RowMat y(x.rows(), d);
        ConstRow gain(g, d), bias(b, d);
        for (Eigen::Index r = 0; r < x.rows(); r++) {
            auto row = x.row(r).array();
            float mean = row.mean();
            float var = (row - mean).square().mean();
            y.row(r) = ((row - mean) / std::sqrt(var + kLayerNormEps)).matrix().cwiseProduct(gain) + bias;
        }
        return y;
    }
};

/** nn.MultiheadAttention with its packed input projection. */
struct Attention {
    /** The projection of the query. */
    Linear q, k, v, out;
    /** The number of heads. */
    int heads = 0;

    /** Makes an empty layer, to be assigned later. */
    Attention() = default;
    /**
     * Takes the weights of an attention layer by name.
     *
     * @param weights the file
     * @param name the name of the layer; {@code name.in_proj_weight}, {@code name.in_proj_bias} and
     *        {@code name.out_proj} are read
     * @param nhead the number of heads
     * @param d the width of the model
     * @throws std::runtime_error when a tensor is missing or has another shape
     */
    Attention(const Weights &weights, const std::string &name, int nhead, int d) : heads(nhead) {
        const Tensor &in = weights.get(name + ".in_proj_weight", {3 * d, d});
        const float *bias = weights.get(name + ".in_proj_bias", {3 * d}).data;
        q = Linear(in.data, bias, d, d);
        k = Linear(in.data + static_cast<size_t>(d) * d, bias + d, d, d);
        v = Linear(in.data + 2 * static_cast<size_t>(d) * d, bias + 2 * d, d, d);
        out = Linear(weights, name + ".out_proj", d, d);
    }

    /**
     * Computes the scaled dot-product attention of the queries over the keys and values, per head.
     *
     * With {@code causal}, query i (the position {@code firstQuery + i}) sees the keys up to its own position only, so
     * {@code key} must have at least {@code firstQuery + query.rows()} rows. The time grows with the product of the
     * numbers of queries and keys.
     *
     * @param query the projected queries, one row each, {@code d} columns
     * @param key the projected keys, one row each, {@code d} columns
     * @param value the projected values, as many rows as {@code key}
     * @param causal whether a query is kept from the keys after its own position
     * @param firstQuery the position of the first query among the keys; used only with {@code causal}
     * @return one row per query, {@code d} columns; the output projection is not applied
     */
    RowMat attend(const RowMat &query, const RowMat &key, const RowMat &value, bool causal, int firstQuery) const {
        int d = static_cast<int>(query.cols());
        int hd = d / heads;
        float scale = 1.0f / std::sqrt(static_cast<float>(hd));
        RowMat result(query.rows(), d);
        for (int h = 0; h < heads; h++) {
            RowMat scores = (query.middleCols(h * hd, hd) * key.middleCols(h * hd, hd).transpose()) * scale;
            for (Eigen::Index i = 0; i < scores.rows(); i++) {
                Eigen::Index visible = causal ? firstQuery + i + 1 : scores.cols();
                float max = scores.row(i).head(visible).maxCoeff();
                float sum = 0;
                for (Eigen::Index j = 0; j < scores.cols(); j++) {
                    float e = j < visible ? std::exp(scores(i, j) - max) : 0.0f;
                    scores(i, j) = e;
                    sum += e;
                }
                scores.row(i) /= sum;
            }
            result.middleCols(h * hd, hd) = scores * value.middleCols(h * hd, hd);
        }
        return result;
    }
};

/**
 * @var Attention::k
 * The projection of the key.
 */
/**
 * @var Attention::v
 * The projection of the value.
 */
/**
 * @var Attention::out
 * The projection of the result of the heads.
 */

/** The two linear layers of a Transformer layer with a ReLU between them. */
struct FeedForward {
    /** The layer that widens a row to {@code dFf}. */
    Linear linear1, linear2;

    /** Makes an empty layer, to be assigned later. */
    FeedForward() = default;
    /**
     * Takes the weights of the two layers by name.
     *
     * @param weights the file
     * @param name the name of the Transformer layer; {@code name.linear1} and {@code name.linear2} are read
     * @param d the width of the model
     * @param dFf the width of the hidden layer
     * @throws std::runtime_error when a tensor is missing or has another shape
     */
    FeedForward(const Weights &weights, const std::string &name, int d, int dFf)
        : linear1(weights, name + ".linear1", dFf, d), linear2(weights, name + ".linear2", d, dFf) {}
    /**
     * Computes the feed-forward part for every row of {@code x}.
     *
     * @param x the input, with {@code d} columns
     * @return the output, of the same size as {@code x}
     */
    RowMat apply(const RowMat &x) const { return linear2.apply(linear1.apply(x).cwiseMax(0.0f)); }
};

/**
 * @var FeedForward::linear2
 * The layer that narrows a row back to {@code d}.
 */

/** One pre-norm layer of the encoder. */
struct EncoderLayer {
    /** The norm before the attention. */
    LayerNorm norm1, norm2;
    /** The attention of the source over itself. */
    Attention selfAttn;
    /** The feed-forward part. */
    FeedForward ff;
};

/**
 * @var EncoderLayer::norm2
 * The norm before the feed-forward part.
 */

/** One pre-norm layer of the decoder. */
struct DecoderLayer {
    /** The norm before the self attention. */
    LayerNorm norm1, norm2, norm3;
    /** The attention of the target over itself. */
    Attention selfAttn, crossAttn;
    /** The feed-forward part. */
    FeedForward ff;
};

/**
 * @var DecoderLayer::norm2
 * The norm before the cross attention.
 */
/**
 * @var DecoderLayer::norm3
 * The norm before the feed-forward part.
 */
/**
 * @var DecoderLayer::crossAttn
 * The attention of the target over the output of the encoder.
 */
} // namespace

/** What the encoder made of one source (see the header). */
struct Transformer::Memory {
    /** The keys of the cross attention, per decoder layer: (source length, d_model). */
    std::vector<RowMat> crossK;
    /** The values of the cross attention, per decoder layer: (source length, d_model). */
    std::vector<RowMat> crossV;
};

/** The weights and the layers (see the header). */
struct Transformer::Impl {
    /** The mapped file; the pointers below point into it. */
    Weights weights;
    /** The sizes of the model, copied from the file. */
    Config config;
    /** The embedding table of the source, (vocabSize, d_model). */
    const float *srcEmbed = nullptr;
    /** The embedding table of the target, (vocabSize, d_model). */
    const float *tgtEmbed = nullptr;
    /** The position table, (max_len, d_model). */
    const float *positions = nullptr;
    /** The square root of d_model, which the embeddings are multiplied by. */
    float embedScale = 0;
    /** The layers of the encoder, in order. */
    std::vector<EncoderLayer> encoder;
    /** The layers of the decoder, in order. */
    std::vector<DecoderLayer> decoder;
    /** The projection of a decoder row to the scores of the vocabulary. */
    Linear outProj;

    /**
     * Runs the decoder layers over the target rows {@code x} (positions {@code firstPosition} onward).
     *
     * With a cache, the keys and values of the earlier positions are taken from it and those of {@code x} are added
     * to it, so the cache grows by the rows of {@code x}; without one, {@code x} is taken as the whole target.
     *
     * @param x the embedded target rows
     * @param memory the keys and values of the cross attention
     * @param cacheK the cached self-attention keys, one matrix per decoder layer; {@code nullptr} for no cache
     * @param cacheV the cached self-attention values, as {@code cacheK}; {@code nullptr} exactly when {@code cacheK} is
     * @param firstPosition the position of the first row of {@code x}; it must be the number of rows in the cache
     * @return the output rows, of the same size as {@code x}; the output projection is not applied
     */
    RowMat decode(RowMat x, const Memory &memory, std::vector<RowMat> *cacheK, std::vector<RowMat> *cacheV,
                  int firstPosition) const {
        for (size_t l = 0; l < decoder.size(); l++) {
            const DecoderLayer &layer = decoder[l];
            RowMat h = layer.norm1.apply(x);
            RowMat q = layer.selfAttn.q.apply(h);
            RowMat k = layer.selfAttn.k.apply(h);
            RowMat v = layer.selfAttn.v.apply(h);
            if (cacheK != nullptr) {
                RowMat &ck = (*cacheK)[l];
                RowMat &cv = (*cacheV)[l];
                Eigen::Index old = ck.rows();
                ck.conservativeResize(old + k.rows(), k.cols());
                cv.conservativeResize(old + v.rows(), v.cols());
                ck.bottomRows(k.rows()) = k;
                cv.bottomRows(v.rows()) = v;
                x += layer.selfAttn.out.apply(layer.selfAttn.attend(q, ck, cv, true, firstPosition));
            } else {
                x += layer.selfAttn.out.apply(layer.selfAttn.attend(q, k, v, true, 0));
            }
            h = layer.norm2.apply(x);
            x += layer.crossAttn.out.apply(
                layer.crossAttn.attend(layer.crossAttn.q.apply(h), memory.crossK[l], memory.crossV[l], false, 0));
            x += layer.ff.apply(layer.norm3.apply(x));
        }
        return x;
    }

    /**
     * Returns the embedding times the square root of d_model, plus the position, for the tokens at
     * {@code firstPosition} onward.
     *
     * @param table the embedding table to read
     * @param ids the token ids, each in [0, vocabSize)
     * @param firstPosition the position of the first token; the last position must be below maxLen
     * @return one row per id
     * @throws std::out_of_range when an id is outside the vocabulary or a position reaches maxLen
     */
    RowMat embed(const float *table, const std::vector<int> &ids, int firstPosition) const {
        int d = config.dModel;
        RowMat x(static_cast<Eigen::Index>(ids.size()), d);
        for (size_t i = 0; i < ids.size(); i++) {
            int pos = firstPosition + static_cast<int>(i);
            if (ids[i] < 0 || ids[i] >= config.vocabSize || pos >= config.maxLen) {
                throw std::out_of_range("token or position out of range");
            }
            x.row(static_cast<Eigen::Index>(i)) = ConstRow(table + static_cast<size_t>(ids[i]) * d, d) * embedScale +
                                                  ConstRow(positions + static_cast<size_t>(pos) * d, d);
        }
        return x;
    }

    /**
     * Loads the file and takes every tensor of the model from it.
     *
     * @param path the path of the weights file
     * @throws std::runtime_error when the file is unreadable or lacks a tensor or has it in another shape
     */
    explicit Impl(const std::string &path) : weights(path), config(weights.config()) {
        // Every tensor is taken with the shape the computation reads it in (Weights::get checks it)
        const int d = config.dModel, ff = config.dFf, h = config.nhead, vocab = config.vocabSize;
        srcEmbed = weights.get("src_embed.weight", {vocab, d}).data;
        tgtEmbed = weights.get("tgt_embed.weight", {vocab, d}).data;
        positions = weights.get("pos_enc.pe", {1, config.maxLen, d}).data;
        embedScale = std::sqrt(static_cast<float>(d));
        for (int i = 0; i < config.encLayers; i++) {
            std::string p = "encoder.layers." + std::to_string(i);
            encoder.push_back({LayerNorm(weights, p + ".norm1", d), LayerNorm(weights, p + ".norm2", d),
                               Attention(weights, p + ".self_attn", h, d), FeedForward(weights, p, d, ff)});
        }
        for (int i = 0; i < config.decLayers; i++) {
            std::string p = "decoder.layers." + std::to_string(i);
            decoder.push_back({LayerNorm(weights, p + ".norm1", d), LayerNorm(weights, p + ".norm2", d),
                               LayerNorm(weights, p + ".norm3", d), Attention(weights, p + ".self_attn", h, d),
                               Attention(weights, p + ".multihead_attn", h, d), FeedForward(weights, p, d, ff)});
        }
        outProj = Linear(weights, "out_proj", vocab, d);
    }
};

Transformer::Transformer(const std::string &weightsPath) : impl_(std::make_unique<Impl>(weightsPath)) {}

Transformer::~Transformer() = default;

const Config &Transformer::config() const { return impl_->config; }

std::shared_ptr<const Transformer::Memory> Transformer::encode(const std::vector<int> &srcIds) const {
    const Impl &m = *impl_;
    RowMat x = m.embed(m.srcEmbed, srcIds, 0);
    for (const EncoderLayer &layer : m.encoder) {
        RowMat h = layer.norm1.apply(x);
        x += layer.selfAttn.out.apply(
            layer.selfAttn.attend(layer.selfAttn.q.apply(h), layer.selfAttn.k.apply(h), layer.selfAttn.v.apply(h),
                                  false, 0));
        x += layer.ff.apply(layer.norm2.apply(x));
    }
    auto memory = std::make_shared<Memory>();
    for (const DecoderLayer &layer : m.decoder) {
        memory->crossK.push_back(layer.crossAttn.k.apply(x));
        memory->crossV.push_back(layer.crossAttn.v.apply(x));
    }
    return memory;
}

std::vector<int> Transformer::greedy(const Memory &memory, int maxTextLen, int barId) const {
    const Impl &m = *impl_;
    std::vector<RowMat> cacheK(m.decoder.size()), cacheV(m.decoder.size());
    std::vector<int> output;
    int token = kBos;
    int textLen = 0;
    for (int step = 0; step < 2 * maxTextLen + 5 && step < m.config.maxLen; step++) {
        RowMat x = m.decode(m.embed(m.tgtEmbed, {token}, step), memory, &cacheK, &cacheV, step);
        RowMat logits = m.outProj.apply(x);
        Eigen::Index next = 0;
        logits.row(0).maxCoeff(&next);  // the first of equal maxima, as argmax in PyTorch
        if (next == kEos) {
            break;
        }
        output.push_back(static_cast<int>(next));
        token = static_cast<int>(next);
        if (token != barId) {
            textLen++;
        }
        if (textLen >= maxTextLen) {
            break;
        }
    }
    return output;
}

std::vector<double> Transformer::logProbabilities(const Memory &memory,
                                                  const std::vector<std::vector<int>> &texts) const {
    const Impl &m = *impl_;
    std::vector<double> result;
    result.reserve(texts.size());
    for (const auto &text : texts) {
        std::vector<int> prefix{kBos};
        prefix.insert(prefix.end(), text.begin(), text.end());
        if (static_cast<int>(prefix.size()) > m.config.maxLen) {
            result.push_back(-INFINITY);
            continue;
        }
        RowMat logits = m.outProj.apply(m.decode(m.embed(m.tgtEmbed, prefix, 0), memory, nullptr, nullptr, 0));
        double sum = 0;
        for (size_t i = 0; i < prefix.size(); i++) {
            auto row = logits.row(static_cast<Eigen::Index>(i)).cast<double>();
            double max = row.maxCoeff();
            double logSum = max + std::log((row.array() - max).exp().sum());
            int next = i + 1 < prefix.size() ? prefix[i + 1] : kEos;
            sum += row(next) - logSum;
        }
        result.push_back(sum);
    }
    return result;
}
} // namespace llmime::model
