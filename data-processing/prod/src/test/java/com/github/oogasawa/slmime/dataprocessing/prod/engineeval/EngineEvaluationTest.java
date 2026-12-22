package com.github.oogasawa.slmime.dataprocessing.prod.engineeval;

import org.junit.jupiter.api.io.TempDir;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.Files;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EngineEvaluationTest {

    private static final Path DUMP = Path.of("/bin/conversion-dump");
    private static final Path WEIGHTS = Path.of("/m/model.bin");
    private static final Path TOKENIZER = Path.of("/m/tokenizer.json");

    @Test
    void theTableOfHintsIsAnArgumentOnlyWhenThereIsOne() {
        assertEquals(List.of("nice", "-n", "19", "/bin/conversion-dump", "/m/model.bin", "/m/tokenizer.json"),
                EngineEvaluation.dumpCommand(DUMP, WEIGHTS, TOKENIZER, null));
        assertEquals(List.of("nice", "-n", "19", "/bin/conversion-dump", "/m/model.bin", "/m/tokenizer.json",
                "/d/hard_words.tsv"),
                EngineEvaluation.dumpCommand(DUMP, WEIGHTS, TOKENIZER, Path.of("/d/hard_words.tsv")));
    }

    @Test
    void stopsTheOtherProcessesWhenOneOfThemFails(@TempDir Path tmp) throws Exception {
        Path dump = tmp.resolve("fake-dump.sh");
        // The shard with the line FAIL ends with an error after a second; the other shard records its process id and
        // waits for a long time.
        Files.writeString(dump, "#!/bin/sh\nread first\nif [ \"$first\" = FAIL ]; then sleep 1; exit 1; fi\n"
                + "echo $$ > \"$1.pid\"\nexec sleep 60\n");
        Files.setPosixFilePermissions(dump, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path requests = tmp.resolve("requests.tsv");
        Files.write(requests, List.of("FAIL", "wait"));
        EngineEvaluation evaluation = new EngineEvaluation(tmp.resolve("out"), dump, 2);
        Path weights = tmp.resolve("model.bin");
        assertThrows(IOException.class,
                () -> evaluation.converse(weights, tmp.resolve("tokenizer.json"), requests, tmp.resolve("answers")));
        Path pidFile = tmp.resolve("model.bin.pid");
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
        ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
        assertFalse(alive, "the second conversion-dump is still running");
    }
}
