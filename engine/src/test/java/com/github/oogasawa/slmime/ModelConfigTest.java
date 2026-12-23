package com.github.oogasawa.slmime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelConfigTest {

    private static final String SIZES = "\"vocab_size\":\"100\",\"d_model\":\"16\",\"nhead\":\"2\","
            + "\"enc_layers\":\"3\",\"dec_layers\":\"4\",\"d_ff\":\"32\",\"max_len\":\"196\"";

    @TempDir
    Path dir;

    @Test
    void aCutHeaderIsRefused() throws IOException {
        Path file = dir.resolve("cut.safetensors");
        Files.write(file, ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).putLong(1000).array());

        assertThrows(IOException.class, () -> ModelConfig.read(file));
    }

    @Test
    void aMissingSizeIsRefused() throws IOException {
        Path file = write("{\"__metadata__\":{\"vocab_size\":\"100\"}}");

        assertThrows(IOException.class, () -> ModelConfig.read(file));
    }

    @Test
    void theSizesAreReadFromTheMetadata() throws IOException {
        Path file = write("{\"__metadata__\":{" + SIZES + ",\"context_chars\":\"100\"},\"t\":{}}   ");

        assertEquals(new ModelConfig(100, 16, 2, 3, 4, 32, 196, 100), ModelConfig.read(file));
    }

    @Test
    void withoutContextCharsTheModelReads48() throws IOException {
        Path file = write("{\"__metadata__\":{" + SIZES + "}}");

        assertEquals(48, ModelConfig.read(file).contextChars());
    }

    private Path write(String header) throws IOException {
        byte[] json = header.getBytes(StandardCharsets.UTF_8);
        Path file = dir.resolve("model.safetensors");
        Files.write(file, ByteBuffer.allocate(8 + json.length).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(json.length).put(json).array());
        return file;
    }
}
