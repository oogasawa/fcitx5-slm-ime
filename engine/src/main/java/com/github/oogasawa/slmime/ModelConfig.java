package com.github.oogasawa.slmime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The sizes of the conversion model, kept as strings in {@code __metadata__} of the header of model.safetensors
 * (data-processing/src/main/python/export_weights.py on main). DJL reads the tensors of the file and skips this
 * part, so it is read here.
 *
 * @param vocabSize    number of tokens
 * @param dModel       width of the model
 * @param nhead        number of attention heads
 * @param encLayers    number of encoder layers
 * @param decLayers    number of decoder layers
 * @param dFf          width of the feed forward layers
 * @param maxLen       number of positions
 * @param contextChars how many characters before the cursor the model was trained to read
 */
public record ModelConfig(int vocabSize, int dModel, int nhead, int encLayers, int decLayers, int dFf, int maxLen,
                          int contextChars) {

    /** For a file that does not say how many characters before the cursor the model reads. */
    private static final int DEFAULT_CONTEXT_CHARS = 48;

    /** No header of these models is larger; a larger length means the file is not a weights file. */
    private static final long LARGEST_HEADER = 1 << 24;

    /** No size of the model is larger than this; larger numbers in a header are damage. */
    private static final int LARGEST_SIZE = 1 << 24;

    /**
     * Reads the sizes from a weights file.
     *
     * @param weights the safetensors file
     * @return the sizes of the model
     * @throws IOException when the file cannot be read, is not a safetensors file or lacks a size
     */
    public static ModelConfig read(Path weights) throws IOException {
        try (InputStream in = Files.newInputStream(weights);
             DataInputStream data = new DataInputStream(in)) {
            long length = Long.reverseBytes(data.readLong());
            if (length <= 0 || length > LARGEST_HEADER) {
                throw new IOException("not a weights file: " + weights);
            }
            byte[] header = new byte[(int) length];
            data.readFully(header);
            JsonElement parsed = JsonParser.parseString(new String(header, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("__metadata__")) {
                throw new IOException("the weights have no __metadata__: " + weights);
            }
            JsonObject metadata = parsed.getAsJsonObject().getAsJsonObject("__metadata__");
            ModelConfig config = new ModelConfig(size(metadata, "vocab_size"), size(metadata, "d_model"),
                    size(metadata, "nhead"), size(metadata, "enc_layers"), size(metadata, "dec_layers"),
                    size(metadata, "d_ff"), size(metadata, "max_len"),
                    metadata.has("context_chars") ? size(metadata, "context_chars") : DEFAULT_CONTEXT_CHARS);
            if (config.dModel % config.nhead != 0) {
                throw new IOException("the weights have a d_model that is not a multiple of nhead");
            }
            return config;
        } catch (EOFException e) {
            throw new IOException("the header of the weights is cut: " + weights, e);
        } catch (JsonParseException | ClassCastException | UnsupportedOperationException e) {
            throw new IOException("the header of the weights is damaged: " + weights, e);
        }
    }

    private static int size(JsonObject metadata, String key) throws IOException {
        if (!metadata.has(key)) {
            throw new IOException("the weights have no " + key);
        }
        try {
            int n = Integer.parseInt(metadata.get(key).getAsString());
            if (n <= 0 || n > LARGEST_SIZE) {
                throw new IOException("the weights have a wrong " + key);
            }
            return n;
        } catch (NumberFormatException e) {
            throw new IOException("the weights have a wrong " + key, e);
        }
    }
}
