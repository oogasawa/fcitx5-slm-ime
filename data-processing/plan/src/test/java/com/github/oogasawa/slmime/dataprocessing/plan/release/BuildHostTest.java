package com.github.oogasawa.slmime.dataprocessing.plan.release;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The time limit and the log of {@link BuildHost#run}, with commands of this machine in place of a container. */
class BuildHostTest {

    @TempDir
    Path directory;

    private BuildHost host(Path log) {
        return new BuildHost("test", log) {
            @Override
            public void close() {
            }

            @Override
            protected List<String> execCommand(List<String> inContainer) {
                return inContainer;
            }

            @Override
            protected byte[] execInput() {
                return new byte[0];
            }

            @Override
            public void start(String image) {
            }
        };
    }

    /** An input of 64 MB, far more than a pipe holds. */
    private static InputStream bigInput() {
        return new InputStream() {
            private long left = 64L << 20;

            @Override
            public int read() {
                return left-- > 0 ? 'x' : -1;
            }
        };
    }

    @Test
    void aCommandThatDoesNotReadItsInputTimesOut() {
        BuildHost host = host(directory.resolve("run.log"));
        long start = System.nanoTime();
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> host.run(List.of("sleep", "20"), bigInput(), null, Duration.ofSeconds(2)));
        assertTrue(e.getMessage().contains("timed out"), e.getMessage());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(15)) < 0,
                "the limit must also count the time of writing the input");
    }

    @Test
    void theOutputBeforeATimeoutIsKeptInTheLog() throws IOException {
        Path log = directory.resolve("run.log");
        BuildHost host = host(log);
        assertThrows(IllegalStateException.class, () -> host.run(List.of("sh", "-c", "echo partial-output; sleep 20"),
                new ByteArrayInputStream(new byte[0]), null, Duration.ofSeconds(2)));
        assertTrue(Files.isRegularFile(log), "the log must be written");
        assertTrue(Files.readString(log).contains("partial-output"), Files.readString(log));
    }

    @Test
    void aFinishedCommandReturnsItsOutputAndIsLogged() throws IOException {
        Path log = directory.resolve("run.log");
        String text = host(log).run(List.of("echo", "done"), new ByteArrayInputStream(new byte[0]), null,
                Duration.ofSeconds(10));
        assertEquals("done\n", text);
        assertEquals("done\n", Files.readString(log));
    }
}
