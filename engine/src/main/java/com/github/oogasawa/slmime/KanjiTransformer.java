package com.github.oogasawa.slmime;

import ai.djl.Device;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.NDScope;
import ai.djl.ndarray.types.Shape;
import ai.djl.ndarray.types.SparseFormat;
import ai.djl.nn.Activation;
import ai.djl.nn.core.Embedding;
import ai.djl.nn.core.Linear;
import ai.djl.nn.norm.LayerNorm;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The conversion model: a character-level encoder-decoder Transformer
 * (data-processing/src/main/python/model/transformer.py on main), computed by PyTorch through DJL from the weights
 * of model.safetensors. The layers are the pre-norm layers of PyTorch (norm_first=True) without a final norm, with
 * ReLU and without dropout. The decoder computes one output position per step and keeps the keys and values of the
 * earlier positions. The computation is the same as that of the C++ engine of version 2 (model/transformer.cpp).
 *
 * <p>It is used by one thread at a time.
 */
public final class KanjiTransformer implements AutoCloseable {

    /** Id of [BOS], the first token fed to the decoder. */
    private static final int BOS_ID = 1;

    /** Id of [EOS], which ends a source and an answer. */
    private static final int EOS_ID = 2;

    /** Id of [PAD]. */
    private static final int PAD_ID = 0;

    private static final float LAYER_NORM_EPS = 1e-5f;

    private final ModelConfig config;

    private final NDManager manager;

    private final NDArray sourceEmbedding;

    private final NDArray targetEmbedding;

    /** (maxLen, dModel) */
    private final NDArray positions;

    private final List<EncoderLayer> encoder = new ArrayList<>();

    private final List<DecoderLayer> decoder = new ArrayList<>();

    private final Affine outProjection;

    private KanjiTransformer(ModelConfig config, NDManager manager, Map<String, NDArray> weights) {
        this.config = config;
        this.manager = manager;
        int d = config.dModel();
        int ff = config.dFf();
        sourceEmbedding = tensor(weights, "src_embed.weight", config.vocabSize(), d);
        targetEmbedding = tensor(weights, "tgt_embed.weight", config.vocabSize(), d);
        positions = tensor(weights, "pos_enc.pe", 1, config.maxLen(), d).reshape(config.maxLen(), d);
        for (int i = 0; i < config.encLayers(); i++) {
            String p = "encoder.layers." + i;
            encoder.add(new EncoderLayer(Norm.of(weights, p + ".norm1", d), Norm.of(weights, p + ".norm2", d),
                    Attention.of(weights, p + ".self_attn", d),
                    Affine.of(weights, p + ".linear1", ff, d), Affine.of(weights, p + ".linear2", d, ff)));
        }
        for (int i = 0; i < config.decLayers(); i++) {
            String p = "decoder.layers." + i;
            decoder.add(new DecoderLayer(Norm.of(weights, p + ".norm1", d), Norm.of(weights, p + ".norm2", d),
                    Norm.of(weights, p + ".norm3", d), Attention.of(weights, p + ".self_attn", d),
                    Attention.of(weights, p + ".multihead_attn", d),
                    Affine.of(weights, p + ".linear1", ff, d), Affine.of(weights, p + ".linear2", d, ff)));
        }
        outProjection = Affine.of(weights, "out_proj", config.vocabSize(), d);
    }

    /** The cross attention and the feed forward of a decoder layer. */
    private NDArray afterSelfAttention(DecoderLayer layer, NDArray x, NDArray keys, NDArray values) {
        NDArray h = layer.norm2().apply(x);
        x = x.add(layer.crossAttention().attend(layer.crossAttention().projectQueries(h), keys, values, null));
        h = layer.norm3().apply(x);
        return x.add(layer.linear2().apply(Activation.relu(layer.linear1().apply(h))));
    }

    @Override
    public void close() {
        manager.close();
    }

    private static void close(NDArray[] arrays) {
        for (NDArray array : arrays) {
            if (array != null) {
                array.close();
            }
        }
    }

    /** @return the sizes of the model */
    public ModelConfig config() {
        return config;
    }

    /** One position (1, 1, dModel) through the decoder; its keys and values are added to the caches. */
    private NDArray decodeStep(NDArray x, Memory memory, NDArray[] cacheKeys, NDArray[] cacheValues) {
        for (int l = 0; l < decoder.size(); l++) {
            DecoderLayer layer = decoder.get(l);
            NDArray h = layer.norm1().apply(x);
            NDList qkv = layer.selfAttention().projectAll(h);
            NDArray key = heads(qkv.get(1));
            NDArray value = heads(qkv.get(2));
            if (cacheKeys[l] != null) {
                NDArray keys = cacheKeys[l].concat(key, 2);
                NDArray values = cacheValues[l].concat(value, 2);
                cacheKeys[l].close();
                cacheValues[l].close();
                key = keys;
                value = values;
            }
            cacheKeys[l] = key;
            cacheValues[l] = value;
            // the new position sees all the cached ones, so there is no mask
            x = x.add(layer.selfAttention().attend(qkv.get(0), key, value, null));
            x = afterSelfAttention(layer, x, memory.keys.get(l), memory.values.get(l));
        }
        return x;
    }

    /**
     * Embedding times the square root of dModel, plus the position, for rows of tokens whose first one is at
     * {@code firstPosition}: (rows, length, dModel).
     */
    private NDArray embed(NDArray table, long[][] ids, int firstPosition) {
        int rows = ids.length;
        int length = ids[0].length;
        if (firstPosition + length > config.maxLen()) {
            throw new IllegalArgumentException("more tokens than the positions of the model");
        }
        long[] flat = new long[rows * length];
        for (int r = 0; r < rows; r++) {
            for (int i = 0; i < length; i++) {
                if (ids[r][i] < 0 || ids[r][i] >= config.vocabSize()) {
                    throw new IllegalArgumentException("token out of range");
                }
                flat[r * length + i] = ids[r][i];
            }
        }
        NDArray items = manager.create(flat, new Shape(rows, length));
        NDArray embedded = Embedding.embedding(items, table, SparseFormat.DENSE).singletonOrThrow();
        NDArray position = positions.get("{}:{}", firstPosition, firstPosition + length);
        return embedded.mul((float) Math.sqrt(config.dModel())).add(position);
    }

    /**
     * Runs the encoder.
     *
     * @param sourceIds the source, ending with EOS as the training rows do
     * @return what the decoder takes from the source; the caller closes it
     */
    public Memory encode(List<Integer> sourceIds) {
        try (NDScope scope = new NDScope()) {
            NDArray x = embed(sourceEmbedding, new long[][] {toLongs(sourceIds)}, 0);
            for (EncoderLayer layer : encoder) {
                NDArray h = layer.norm1().apply(x);
                NDList qkv = layer.selfAttention().projectAll(h);
                x = x.add(layer.selfAttention().attend(qkv.get(0), heads(qkv.get(1)), heads(qkv.get(2)), null));
                h = layer.norm2().apply(x);
                x = x.add(layer.linear2().apply(Activation.relu(layer.linear1().apply(h))));
            }
            List<NDArray> keys = new ArrayList<>();
            List<NDArray> values = new ArrayList<>();
            for (DecoderLayer layer : decoder) {
                NDList kv = layer.crossAttention().projectKeysValues(x);
                keys.add(heads(kv.get(0)));
                values.add(heads(kv.get(1)));
            }
            keys.forEach(NDScope::unregister);
            values.forEach(NDScope::unregister);
            return new Memory(keys, values);
        }
    }

    /**
     * Greedy decoding. Stops at EOS, or when {@code maxTextLen} tokens other than {@code barId} are written (the '|'
     * between the bunsetsu are not counted), or after 2 * maxTextLen + 5 steps, or when the steps reach the
     * positions of the model.
     *
     * @param memory     the encoded source
     * @param maxTextLen the most tokens of the text
     * @param barId      the token of '|'
     * @return the output tokens
     */
    public List<Integer> greedy(Memory memory, int maxTextLen, int barId) {
        List<Integer> output = new ArrayList<>();
        NDArray[] cacheKeys = new NDArray[decoder.size()];
        NDArray[] cacheValues = new NDArray[decoder.size()];
        int token = BOS_ID;
        int textLen = 0;
        try {
            for (int step = 0; step < 2 * maxTextLen + 5 && step < config.maxLen(); step++) {
                int next;
                try (NDScope scope = new NDScope()) {
                    NDArray x = embed(targetEmbedding, new long[][] {{token}}, step);
                    next = (int) outProjection.apply(decodeStep(x, memory, cacheKeys, cacheValues))
                            .argMax().getLong();
                    Arrays.stream(cacheKeys).forEach(NDScope::unregister);
                    Arrays.stream(cacheValues).forEach(NDScope::unregister);
                }
                if (next == EOS_ID) {
                    break;
                }
                output.add(next);
                token = next;
                if (token != barId) {
                    textLen++;
                }
                if (textLen >= maxTextLen) {
                    break;
                }
            }
            return output;
        } finally {
            close(cacheKeys);
            close(cacheValues);
        }
    }

    /** (rows, length, dModel) to (rows, heads, length, dModel / heads). */
    private NDArray heads(NDArray x) {
        Shape shape = x.getShape();
        return x.reshape(shape.get(0), shape.get(1), config.nhead(), config.dModel() / config.nhead())
                .transpose(0, 2, 1, 3);
    }

    /**
     * Loads the weights of a model.
     *
     * @param weights the safetensors file
     * @return the model
     * @throws IOException when the file cannot be read or is not the weights of such a model
     */
    public static KanjiTransformer load(Path weights) throws IOException {
        ModelConfig config = ModelConfig.read(weights);
        NDManager manager = NDManager.newBaseManager(Device.cpu(), "PyTorch");
        try (InputStream in = new BufferedInputStream(Files.newInputStream(weights))) {
            Map<String, NDArray> byName = new HashMap<>();
            for (NDArray array : NDList.decode(manager, in)) {
                byName.put(array.getName(), array);
            }
            return new KanjiTransformer(config, manager, byName);
        } catch (IOException | RuntimeException e) {
            manager.close();
            throw e;
        }
    }

    /**
     * The log probability that the model writes each text, and EOS after it, from BOS.
     *
     * @param memory the encoded source
     * @param texts  the tokens of the texts
     * @return one value per text; negative infinity for a text longer than the positions of the model
     */
    public double[] logProbabilities(Memory memory, List<List<Integer>> texts) {
        double[] result = new double[texts.size()];
        Arrays.fill(result, Double.NEGATIVE_INFINITY);
        List<Integer> fitting = new ArrayList<>();
        int longest = 0;
        for (int t = 0; t < texts.size(); t++) {
            if (texts.get(t).size() < config.maxLen()) {
                fitting.add(t);
                longest = Math.max(longest, texts.get(t).size());
            }
        }
        if (fitting.isEmpty()) {
            return result;
        }
        // All texts at once: BOS, the text, then padding to the longest. The padding follows the text, and no
        // position sees a later one, so it does not change the values of the positions of the text.
        int length = longest + 1;
        long[][] inputs = new long[fitting.size()][length];
        for (int row = 0; row < inputs.length; row++) {
            List<Integer> text = texts.get(fitting.get(row));
            Arrays.fill(inputs[row], PAD_ID);
            inputs[row][0] = BOS_ID;
            for (int i = 0; i < text.size(); i++) {
                inputs[row][i + 1] = text.get(i);
            }
        }
        try (NDScope scope = new NDScope()) {
            NDArray x = embed(targetEmbedding, inputs, 0);
            float[] mask = new float[length * length];
            for (int i = 0; i < length; i++) {
                Arrays.fill(mask, i * length + i + 1, (i + 1) * length, Float.NEGATIVE_INFINITY);
            }
            NDArray causal = manager.create(mask, new Shape(length, length));
            for (int l = 0; l < decoder.size(); l++) {
                DecoderLayer layer = decoder.get(l);
                NDArray h = layer.norm1().apply(x);
                NDList qkv = layer.selfAttention().projectAll(h);
                x = x.add(layer.selfAttention().attend(qkv.get(0), heads(qkv.get(1)), heads(qkv.get(2)), causal));
                x = afterSelfAttention(layer, x, memory.keys.get(l), memory.values.get(l));
            }
            int vocab = config.vocabSize();
            float[] logProbabilities = outProjection.apply(x).logSoftmax(2).toFloatArray();
            for (int row = 0; row < inputs.length; row++) {
                List<Integer> text = texts.get(fitting.get(row));
                int base = row * length * vocab;
                double sum = logProbabilities[base + text.size() * vocab + EOS_ID];
                for (int i = 0; i < text.size(); i++) {
                    sum += logProbabilities[base + i * vocab + text.get(i)];
                }
                result[fitting.get(row)] = sum;
            }
        }
        return result;
    }

    private static NDArray tensor(Map<String, NDArray> weights, String name, long... shape) {
        NDArray array = weights.get(name);
        if (array == null) {
            throw new IllegalArgumentException("the weights have no tensor " + name);
        }
        if (!Arrays.equals(array.getShape().getShape(), shape)) {
            throw new IllegalArgumentException("the tensor " + name + " of the weights has another shape");
        }
        return array;
    }

    private static long[] toLongs(List<Integer> ids) {
        return ids.stream().mapToLong(Integer::longValue).toArray();
    }

    /**
     * What the encoder made of one source: the keys and values that the cross attention of every decoder layer
     * takes from it.
     */
    public static final class Memory implements AutoCloseable {

        private final List<NDArray> keys;
        private final List<NDArray> values;

        private Memory(List<NDArray> keys, List<NDArray> values) {
            this.keys = keys;
            this.values = values;
        }

        @Override
        public void close() {
            keys.forEach(NDArray::close);
            values.forEach(NDArray::close);
        }
    }

    /** nn.Linear: y = x W^T + b. */
    private record Affine(NDArray weight, NDArray bias) {

        static Affine of(Map<String, NDArray> weights, String name, int out, int in) {
            return new Affine(tensor(weights, name + ".weight", out, in), tensor(weights, name + ".bias", out));
        }

        NDArray apply(NDArray x) {
            return Linear.linear(x, weight, bias).singletonOrThrow();
        }
    }

    /**
     * nn.MultiheadAttention with its packed input projection: {@code all} makes q, k and v, {@code queries} and
     * {@code keysValues} are its two parts for the cross attention.
     */
    private record Attention(Affine all, Affine queries, Affine keysValues, Affine out) {

        static Attention of(Map<String, NDArray> weights, String name, int d) {
            NDArray weight = tensor(weights, name + ".in_proj_weight", 3L * d, d);
            NDArray bias = tensor(weights, name + ".in_proj_bias", 3L * d);
            return new Attention(new Affine(weight, bias),
                    new Affine(weight.get("0:{}", d), bias.get("0:{}", d)),
                    new Affine(weight.get("{}:", d), bias.get("{}:", d)),
                    Affine.of(weights, name + ".out_proj", d, d));
        }

        /**
         * Scaled dot-product attention of the queries (rows, n, dModel) over keys and values
         * (rows or 1, heads, m, dModel / heads), then the output projection. {@code mask} is added to the scores
         * (n, m); null for none.
         */
        NDArray attend(NDArray query, NDArray keys, NDArray values, NDArray mask) {
            Shape shape = query.getShape();
            long heads = keys.getShape().get(1);
            long headDim = keys.getShape().get(3);
            NDArray q = query.reshape(shape.get(0), shape.get(1), heads, headDim).transpose(0, 2, 1, 3);
            NDArray scores = q.matMul(keys.transpose(0, 1, 3, 2)).mul((float) (1 / Math.sqrt(headDim)));
            if (mask != null) {
                scores = scores.add(mask);
            }
            NDArray result = scores.softmax(3).matMul(values).transpose(0, 2, 1, 3).reshape(shape);
            return out.apply(result);
        }

        NDList projectAll(NDArray x) {
            return all.apply(x).split(3, 2);
        }

        NDList projectKeysValues(NDArray x) {
            return keysValues.apply(x).split(2, 2);
        }

        NDArray projectQueries(NDArray x) {
            return queries.apply(x);
        }
    }

    /** nn.LayerNorm over the last dimension. */
    private record Norm(NDArray gain, NDArray bias) {

        static Norm of(Map<String, NDArray> weights, String name, int d) {
            return new Norm(tensor(weights, name + ".weight", d), tensor(weights, name + ".bias", d));
        }

        NDArray apply(NDArray x) {
            return LayerNorm.layerNorm(x, new Shape(gain.size()), gain, bias, LAYER_NORM_EPS).singletonOrThrow();
        }
    }

    private record EncoderLayer(Norm norm1, Norm norm2, Attention selfAttention, Affine linear1, Affine linear2) {
    }

    private record DecoderLayer(Norm norm1, Norm norm2, Norm norm3, Attention selfAttention,
                                Attention crossAttention, Affine linear1, Affine linear2) {
    }
}
