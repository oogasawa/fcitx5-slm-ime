package com.github.oogasawa.slmime;

import ai.djl.Device;
import ai.djl.MalformedModelException;
import ai.djl.ndarray.NDArray;
import ai.djl.ndarray.NDList;
import ai.djl.ndarray.NDManager;
import ai.djl.ndarray.NDScope;
import ai.djl.ndarray.types.DataType;
import ai.djl.ndarray.types.Shape;
import ai.djl.repository.zoo.Criteria;
import ai.djl.repository.zoo.ModelNotFoundException;
import ai.djl.repository.zoo.ZooModel;
import ai.djl.training.ParameterStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The conversion model: a character-level encoder-decoder Transformer
 * (data-processing/src/main/python/model/transformer.py on main), computed by PyTorch through DJL from the
 * TorchScript file model.pt, which data-processing/src/main/python/export_torchscript.py on main writes. The file
 * is one module with the methods encoder, decoder, crosskv and step, so that every weight is stored once; the last
 * two are the decoder that computes one output position per step and keeps the keys and values of the earlier
 * positions.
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

    private final ZooModel<NDList, NDList> model;

    private final ModelConfig config;

    private final NDManager manager;

    private final ParameterStore parameters;

    // An array with one of these names among the inputs tells DJL which method of the module to run

    private final NDArray crosskvMethod;

    private final NDArray decoderMethod;

    private final NDArray encoderMethod;

    private final NDArray stepMethod;

    private KanjiTransformer(ZooModel<NDList, NDList> model, ModelConfig config, NDManager manager) {
        this.model = model;
        this.config = config;
        this.manager = manager;
        parameters = new ParameterStore(manager, false);
        crosskvMethod = method("crosskv");
        decoderMethod = method("decoder");
        encoderMethod = method("encoder");
        stepMethod = method("step");
    }

    /** Runs one method of the module; the results belong to the current scope. */
    private NDList call(NDArray method, NDArray... inputs) {
        NDList list = new NDList(inputs);
        list.add(method);
        return model.getBlock().forward(parameters, list, false);
    }

    @Override
    public void close() {
        manager.close();
        model.close();
    }

    private static void close(NDArray... arrays) {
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

    /**
     * Runs the encoder.
     *
     * @param sourceIds the source, ending with EOS as the training rows do
     * @return what the decoder takes from the source; the caller closes it
     */
    public Memory encode(List<Integer> sourceIds) {
        int length = sourceIds.size();
        if (length > config.maxLen()) {
            throw new IllegalArgumentException("more tokens than the positions of the model");
        }
        try (NDScope scope = new NDScope()) {
            Shape shape = new Shape(1, length);
            NDArray source = manager.create(sourceIds.stream().mapToLong(Integer::longValue).toArray(), shape);
            NDArray memory = call(encoderMethod, source, manager.zeros(shape, DataType.BOOLEAN)).get(0);
            NDList cross = call(crosskvMethod, memory);
            Memory result = new Memory(memory, cross.get(0), cross.get(1));
            NDScope.unregister(result.encoded);
            NDScope.unregister(result.keys);
            NDScope.unregister(result.values);
            return result;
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
        // (layers, 1, heads, positions so far, head width), the shape of the cross keys with no position yet
        long[] shape = memory.keys.getShape().getShape().clone();
        shape[3] = 0;
        NDArray selfKeys = manager.zeros(new Shape(shape));
        NDArray selfValues = manager.zeros(new Shape(shape));
        int token = BOS_ID;
        int textLen = 0;
        try {
            for (int step = 0; step < 2 * maxTextLen + 5 && step < config.maxLen(); step++) {
                int next;
                try (NDScope scope = new NDScope()) {
                    NDList result = call(stepMethod, manager.create(new long[] {token}, new Shape(1, 1)),
                            manager.create(new long[] {step}), selfKeys, selfValues, memory.keys, memory.values);
                    next = (int) result.get(0).argMax().getLong();
                    close(selfKeys, selfValues);
                    selfKeys = result.get(1);
                    selfValues = result.get(2);
                    NDScope.unregister(selfKeys);
                    NDScope.unregister(selfValues);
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
            close(selfKeys, selfValues);
        }
    }

    /**
     * Loads a model.
     *
     * @param weights model.pt
     * @return the model
     * @throws IOException when the file cannot be read or is not such a model
     */
    public static KanjiTransformer load(Path weights) throws IOException {
        if (!Files.isRegularFile(weights)) {
            throw new IOException("no model file: " + weights);
        }
        Path file = weights.toAbsolutePath();
        ZooModel<NDList, NDList> model;
        try {
            model = Criteria.builder()
                    .setTypes(NDList.class, NDList.class)
                    .optModelPath(file.getParent())
                    .optModelName(file.getFileName().toString())
                    .optEngine("PyTorch")
                    .optDevice(Device.cpu())
                    .optOption("extraFiles", "max_len,context_chars")
                    .build()
                    .loadModel();
        } catch (ModelNotFoundException | MalformedModelException | RuntimeException e) {
            throw new IOException("the model cannot be loaded: " + weights, e);
        }
        try {
            ModelConfig config = ModelConfig.of(model.getProperty("max_len"), model.getProperty("context_chars"));
            return new KanjiTransformer(model, config, NDManager.newBaseManager(Device.cpu(), "PyTorch"));
        } catch (IOException | RuntimeException e) {
            model.close();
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
        int rows = fitting.size();
        int length = longest + 1;
        long[] inputs = new long[rows * length];
        Arrays.fill(inputs, PAD_ID);
        for (int row = 0; row < rows; row++) {
            List<Integer> text = texts.get(fitting.get(row));
            inputs[row * length] = BOS_ID;
            for (int i = 0; i < text.size(); i++) {
                inputs[row * length + i + 1] = text.get(i);
            }
        }
        boolean[] future = new boolean[length * length];
        for (int i = 0; i < length; i++) {
            Arrays.fill(future, i * length + i + 1, (i + 1) * length, true);
        }
        try (NDScope scope = new NDScope()) {
            long sourceLength = memory.encoded.getShape().get(1);
            NDArray logits = call(decoderMethod,
                    manager.create(inputs, new Shape(rows, length)),
                    memory.encoded.repeat(0, rows),
                    manager.create(future, new Shape(length, length)),
                    manager.zeros(new Shape(rows, length), DataType.BOOLEAN),
                    manager.zeros(new Shape(rows, sourceLength), DataType.BOOLEAN)).get(0);
            int vocab = (int) logits.getShape().get(2);
            float[] logProbabilities = logits.logSoftmax(2).toFloatArray();
            for (int row = 0; row < rows; row++) {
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

    private NDArray method(String name) {
        NDArray marker = manager.create(0f);
        marker.setName("module_method:" + name);
        return marker;
    }

    /**
     * What the encoder made of one source: its output, which the decoder reads, and the keys and values that the
     * cross attention of every decoder layer takes from that output, which the steps read.
     */
    public static final class Memory implements AutoCloseable {

        private final NDArray encoded;
        private final NDArray keys;
        private final NDArray values;

        private Memory(NDArray encoded, NDArray keys, NDArray values) {
            this.encoded = encoded;
            this.keys = keys;
            this.values = values;
        }

        @Override
        public void close() {
            KanjiTransformer.close(encoded, keys, values);
        }
    }
}
