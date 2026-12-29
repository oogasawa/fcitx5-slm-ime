package com.github.oogasawa.slmime.dataprocessing.plan.train;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The checks of {@link B200TrainingJob} that run before anything is submitted. They do not touch Slurm. */
class B200TrainingJobTest {

    @TempDir Path dir;

    @Test
    void aLinkToDifferentDataIsRefusedBecauseTheRunWouldResumeFromTheOldOne() throws IOException {
        Path link = dir.resolve("train.tsv");
        Files.createSymbolicLink(link, dir.resolve("old-train.tsv").toAbsolutePath());
        IOException e = assertThrows(IOException.class,
                () -> B200TrainingJob.checkSameData(link, dir.resolve("new-train.tsv")));
        assertTrue(e.getMessage().contains("old-train.tsv"), e.getMessage());
    }

    @Test
    void aLinkToTheSameDataOrNoLinkIsAccepted() throws IOException {
        Path link = dir.resolve("train.tsv");
        assertDoesNotThrow(() -> B200TrainingJob.checkSameData(link, dir.resolve("a.tsv")));
        Files.createSymbolicLink(link, dir.resolve("a.tsv").toAbsolutePath());
        assertDoesNotThrow(() -> B200TrainingJob.checkSameData(link, dir.resolve("a.tsv")));
    }

    @Test
    void aJobThatWroteNoCheckpointFailsBecauseItMayHaveBeenCancelled() throws IOException {
        Checkpoint best = new Checkpoint(dir.resolve("best.pt"));
        assertThrows(IOException.class, () -> B200TrainingJob.checkWritten(best));
        Files.writeString(best.file(), "weights");
        assertDoesNotThrow(() -> B200TrainingJob.checkWritten(best));
    }
}
