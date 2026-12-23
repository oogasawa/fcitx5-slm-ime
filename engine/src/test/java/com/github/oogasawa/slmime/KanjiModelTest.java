package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The model as the server uses it, with a small model whose weights are random numbers of a fixed seed. The expected
 * scores are those that Transformer::logProbabilities of the C++ engine of version 2 (main 635e87a) gives for the
 * same weights, source and texts.
 */
class KanjiModelTest {

    private static final int VOCAB = 12;
    private static final int D = 8;
    private static final int FF = 16;
    private static final int LAYERS = 2;
    private static final int MAX_LEN = 32;
    /** Left in target/ so that the same files can be given to the C++ engine. */
    private static final Path DIRECTORY = Path.of("target", "tiny-model");
    private static final Path WEIGHTS = DIRECTORY.resolve("model.safetensors");
    private static final Path TOKENIZER = DIRECTORY.resolve("tokenizer.json");
    private static final Path NO_DICTIONARY = DIRECTORY.resolve("no-dictionary.tsv");

    /** The tensors of the model, written as a safetensors file. */
    private static final class Weights {
        private final Random random = new Random(1);
        private final StringBuilder header = new StringBuilder("{\"__metadata__\":{\"vocab_size\":\"" + VOCAB
                + "\",\"d_model\":\"" + D + "\",\"nhead\":\"2\",\"enc_layers\":\"" + LAYERS + "\",\"dec_layers\":\""
                + LAYERS + "\",\"d_ff\":\"" + FF + "\",\"max_len\":\"" + MAX_LEN + "\",\"context_chars\":\"4\"}");
        private final List<float[]> data = new ArrayList<>();
        private long offset;

        private void add(String name, int... shape) {
            int count = 1;
            StringBuilder sizes = new StringBuilder();
            for (int size : shape) {
                count *= size;
                sizes.append(sizes.length() == 0 ? "" : ",").append(size);
            }
            float[] values = new float[count];
            for (int i = 0; i < count; i++) {
                values[i] = random.nextFloat() * 1.4f - 0.7f;
            }
            data.add(values);
            header.append(",\"").append(name).append("\":{\"dtype\":\"F32\",\"shape\":[").append(sizes)
                    .append("],\"data_offsets\":[").append(offset).append(',').append(offset + 4L * count)
                    .append("]}");
            offset += 4L * count;
        }

        private void addAffine(String name, int out, int in) {
            add(name + ".weight", out, in);
            add(name + ".bias", out);
        }

        private void addAttention(String name) {
            add(name + ".in_proj_weight", 3 * D, D);
            add(name + ".in_proj_bias", 3 * D);
            addAffine(name + ".out_proj", D, D);
        }

        private void addNorm(String name) {
            add(name + ".weight", D);
            add(name + ".bias", D);
        }

        private void write(Path file) throws IOException {
            header.append('}');
            // the data starts at a multiple of 64 bytes, as data-processing/src/main/python/export_weights.py on main
            // writes it; the C++ engine needs that to read the file
            while ((8 + header.toString().getBytes(StandardCharsets.UTF_8).length) % 64 != 0) {
                header.append(' ');
            }
            byte[] json = header.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = Files.newOutputStream(file)) {
                out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(json.length).array());
                out.write(json);
                for (float[] values : data) {
                    ByteBuffer bytes = ByteBuffer.allocate(4 * values.length).order(ByteOrder.LITTLE_ENDIAN);
                    bytes.asFloatBuffer().put(values);
                    out.write(bytes.array());
                }
            }
        }
    }

    @BeforeAll
    static void writeModel() throws IOException {
        Files.createDirectories(DIRECTORY);
        Files.writeString(TOKENIZER, "{\"[PAD]\": 0, \"[BOS]\": 1, \"[EOS]\": 2, \"[UNK]\": 3, \"[SEP]\": 4, "
                + "\"|\": 5, \"か\": 6, \"ん\": 7, \"じ\": 8, \"漢\": 9, \"字\": 10, \"感\": 11}");
        Weights w = new Weights();
        w.add("src_embed.weight", VOCAB, D);
        w.add("tgt_embed.weight", VOCAB, D);
        w.add("pos_enc.pe", 1, MAX_LEN, D);
        for (int i = 0; i < LAYERS; i++) {
            for (String p : List.of("encoder.layers." + i, "decoder.layers." + i)) {
                w.addNorm(p + ".norm1");
                w.addNorm(p + ".norm2");
                w.addAttention(p + ".self_attn");
                w.addAffine(p + ".linear1", FF, D);
                w.addAffine(p + ".linear2", D, FF);
            }
            w.addNorm("decoder.layers." + i + ".norm3");
            w.addAttention("decoder.layers." + i + ".multihead_attn");
        }
        w.addAffine("out_proj", VOCAB, D);
        w.write(WEIGHTS);
    }

    @Test
    void theScoresAreThoseOfTheCppEngine() throws Exception {
        try (KanjiModel model = new KanjiModel(WEIGHTS, TOKENIZER, NO_DICTIONARY)) {
            double[] scores = model.scores("かんじ", "漢字", List.of("漢字", "感じ", ""));
            assertArrayEquals(new double[] {-2.672414279, -27.561899138, -3.299735983}, scores, 1e-4);
        }
    }

    @Test
    void onlyTheFirstTextsAreScoredAndALongReadingIsNot() throws Exception {
        try (KanjiModel model = new KanjiModel(WEIGHTS, TOKENIZER, NO_DICTIONARY)) {
            double[] scores = model.scores("かんじ", "", Collections.nCopies(KanjiModel.MOST_SCORED + 1, "漢字"));
            assertEquals(scores[0], scores[KanjiModel.MOST_SCORED - 1], 1e-5);
            assertEquals(Double.NEGATIVE_INFINITY, scores[KanjiModel.MOST_SCORED]);
            assertNull(model.scores("か".repeat(LongReading.LONGEST_PIECE + 1), "", List.of("漢")));
        }
    }
}
