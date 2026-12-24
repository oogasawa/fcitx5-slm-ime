package com.github.oogasawa.slmime;

import java.io.IOException;

/**
 * The sizes of the conversion model that the server needs, kept as decimal text in the extra files of model.pt
 * (data-processing/src/main/python/export_torchscript.py on main).
 *
 * @param maxLen       number of positions
 * @param contextChars how many characters before the cursor the model was trained to read
 */
public record ModelConfig(int maxLen, int contextChars) {

    /** No size of the model is larger than this; larger numbers in a file are damage. */
    private static final int LARGEST_SIZE = 1 << 24;

    /**
     * Reads the sizes from the text of the extra files.
     *
     * @param maxLen       the text of the extra file max_len; null or empty when the model has none
     * @param contextChars the text of the extra file context_chars; null or empty when the model has none
     * @return the sizes of the model
     * @throws IOException when a size is missing or is not a number a model can have
     */
    static ModelConfig of(String maxLen, String contextChars) throws IOException {
        return new ModelConfig(size("max_len", maxLen), size("context_chars", contextChars));
    }

    private static int size(String name, String text) throws IOException {
        if (text == null || text.isBlank()) {
            throw new IOException("the model has no " + name);
        }
        try {
            int n = Integer.parseInt(text.strip());
            if (n <= 0 || n > LARGEST_SIZE) {
                throw new IOException("the model has a wrong " + name);
            }
            return n;
        } catch (NumberFormatException e) {
            throw new IOException("the model has a wrong " + name, e);
        }
    }
}
