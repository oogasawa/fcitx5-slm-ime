package com.github.oogasawa.slmime.dataprocessing.plan.data;

import java.nio.file.Path;

/**
 * The weight file that SLM-IME reads, converted from a {@link Checkpoint}, with the character table of its model.
 *
 * @param file      the path of the weight file, {@code ~/slm-ime-train/weights/<run name>.safetensors} on at022vm02
 * @param tokenizer the path of the {@code tokenizer.json} of the model, {@code ~/slm-ime-train/data/<run name>/}
 *                  {@code tokenizer.json} on at022vm02
 */
public record WeightFile(Path file, Path tokenizer) {

    /**
     * Creates a weight file whose character table is not known yet (the steps of strategy 2 still use this).
     *
     * @param file the path of the weight file
     */
    public WeightFile(Path file) {
        this(file, null);
    }
}
