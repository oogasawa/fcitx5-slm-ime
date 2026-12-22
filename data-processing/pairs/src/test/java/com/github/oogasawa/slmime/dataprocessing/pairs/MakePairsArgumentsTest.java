package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of the arguments of {@link MakePairs}. */
class MakePairsArgumentsTest {

    @TempDir
    Path dir;

    @Test
    void noWorkersIsAnError() {
        assertThrows(IllegalArgumentException.class,
                () -> MakePairs.make("http://127.0.0.1:1/v1/chat/completions", "m", 0, List.of(dir.resolve("c.tsv")),
                        dir));
    }

    @Test
    void aUrlMayHaveAnEqualSignInItsQuery() {
        MakePairs.Endpoint endpoint = MakePairs.Endpoint.parse("http://h:1/v1/chat/completions?a=b=model-x=4");
        assertEquals("http://h:1/v1/chat/completions?a=b", endpoint.url());
        assertEquals("model-x", endpoint.model());
        assertEquals(4, endpoint.workers());
    }
}
