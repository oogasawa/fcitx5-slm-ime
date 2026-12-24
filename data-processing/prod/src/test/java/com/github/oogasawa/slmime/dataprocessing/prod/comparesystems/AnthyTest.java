package com.github.oogasawa.slmime.dataprocessing.prod.comparesystems;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** Tests that a failure of Anthy stops the comparison instead of counting as an answer. */
class AnthyTest {

    /** Zero and the length of a text, which are what the functions return when they succeed, are accepted. */
    @Test
    void acceptsSuccess() {
        assertDoesNotThrow(() -> Anthy.requireSuccess("anthy_set_string", 0));
        assertDoesNotThrow(() -> Anthy.requireSuccess("anthy_get_segment", 6));
    }

    /** A negative result is refused, and the message names the function. */
    @Test
    void refusesFailure() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> Anthy.requireSuccess("anthy_get_segment", -1));
        assertEquals("anthy_get_segment failed: -1", e.getMessage());
    }
}
