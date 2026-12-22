package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs make_chunks on the three test Parquet files and compares every output file, byte for byte, with what the
 * Python program wrote for the same files (its main() run with the Hugging Face calls replaced by a local directory).
 */
class MakeChunksTest {

    private static final String COMMIT = "abcdef0123";

    private static String stdoutOf(MakeChunks.Config cfg) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(out, true, StandardCharsets.UTF_8);
        new MakeChunks(cfg, new LocalDatasetSource(TestFiles.resource("parquet"), COMMIT), ps, ps).run();
        return out.toString(StandardCharsets.UTF_8);
    }

    /** The lines of the output of Python or Java without the progress lines (they have the elapsed time). */
    private static List<String> stable(String stdout) {
        return stdout.lines().filter(l -> !l.startsWith("file ")).map(l -> l.replaceAll(" of .*$", "")).toList();
    }

    @Test
    void firstSampleAndSecondSampleThatExcludesTheFirstAreAsPythonWritesThem(@TempDir Path tmp) throws IOException {
        MakeChunks.Config a = new MakeChunks.Config();
        a.outDir = tmp.resolve("a");
        a.seed = 3;
        a.chunkSentences = 20;
        String outA = stdoutOf(a);
        TestFiles.assertSameTree(TestFiles.resource("chunks_a"), a.outDir);
        assertEquals(stable(Files.readString(TestFiles.resource("chunks_a.stdout.txt"))), stable(outA));

        MakeChunks.Config b = new MakeChunks.Config();
        b.outDir = tmp.resolve("b");
        b.seed = 4;
        b.firstChunk = 100;
        b.exclude = a.outDir;
        b.rowGroupsPerFile = 8;
        b.runLength = 4;
        b.chunkSentences = 15;
        String outB = stdoutOf(b);
        TestFiles.assertSameTree(TestFiles.resource("chunks_b"), b.outDir);
        assertEquals(stable(Files.readString(TestFiles.resource("chunks_b.stdout.txt"))), stable(outB));
    }

    @Test
    void aFailureToWriteIsNotTakenForAnUnreadableFile(@TempDir Path tmp) throws IOException {
        MakeChunks.Config cfg = new MakeChunks.Config();
        cfg.outDir = tmp.resolve("w");
        cfg.seed = 3;
        cfg.chunkSentences = 20;
        // a directory where the first chunk file has to be written
        Files.createDirectories(cfg.outDir.resolve("fw_0000000.tsv"));
        assertThrows(IOException.class, () -> stdoutOf(cfg));
    }

    @Test
    void nothingIsLeftOpenWhenTheExcludedDirectoryCannotBeRead(@TempDir Path tmp) {
        MakeChunks.Config cfg = new MakeChunks.Config();
        cfg.outDir = tmp.resolve("w");
        cfg.exclude = tmp.resolve("no-such-directory");
        assertThrows(IOException.class, () -> stdoutOf(cfg));
        // the file of the provenance is opened only after the input is known to be usable
        assertFalse(Files.exists(cfg.outDir.resolve("provenance.tsv")));
    }
}
