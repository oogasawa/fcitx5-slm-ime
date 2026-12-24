package com.github.oogasawa.slmime;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ModelConfigTest {

    @Test
    void aMissingSizeIsRefused() {
        assertThrows(IOException.class, () -> ModelConfig.of("196", null));
        assertThrows(IOException.class, () -> ModelConfig.of("", "100"));
    }

    @Test
    void aWrongSizeIsRefused() {
        assertThrows(IOException.class, () -> ModelConfig.of("many", "100"));
        assertThrows(IOException.class, () -> ModelConfig.of("196", "0"));
    }

    @Test
    void theSizesAreReadFromTheText() throws IOException {
        assertEquals(new ModelConfig(196, 100), ModelConfig.of("196", "100\n"));
    }
}
