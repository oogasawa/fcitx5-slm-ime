package com.github.oogasawa.slmime.dataprocessing.plan.train;

import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import com.github.oogasawa.slmime.dataprocessing.plan.data.WeightFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

/**
 * Converts the checkpoint of a model into the weight file that SLM-IME reads, with {@code export_weights.py}
 * (a PyTorch program, so it stays Python). The program is in {@link B200TrainingJob#TRAIN_HOME} on at022vm02, as
 * {@code train.py} is, and is run with the virtual environment there.
 */
public final class WeightExporter {

    private static final Logger logger = Logger.getLogger(WeightExporter.class.getName());

    /** The first 8 bytes of a weight file. */
    static final String MAGIC = "SLMIMEW1";

    private WeightExporter() {
    }

    /**
     * Writes {@code ~/slm-ime-train/weights/<run name>.bin} from the checkpoint and checks its first bytes.
     *
     * @param job          the training job that made the checkpoint; its run name names the weight file
     * @param checkpoint   the checkpoint to convert
     * @param contextChars the number of characters of context that the model was trained with; the engine takes this
     *                     many characters of the context from the weight file
     * @return the weight file and the character table of the model
     * @throws IOException          if the program fails or the file does not start with the magic bytes
     * @throws InterruptedException if the wait for the program is interrupted
     */
    public static WeightFile export(B200TrainingJob job, Checkpoint checkpoint, int contextChars)
            throws IOException, InterruptedException {
        Path weights = Files.createDirectories(B200TrainingJob.TRAIN_HOME.resolve("weights"))
                .resolve(job.runName() + ".bin");
        Process process = new ProcessBuilder(List.of(
                B200TrainingJob.TRAIN_HOME.resolve("venv/bin/python").toString(),
                B200TrainingJob.TRAIN_HOME.resolve("export_weights.py").toString(),
                checkpoint.file().toString(), weights.toString(), Integer.toString(contextChars)))
                .directory(B200TrainingJob.TRAIN_HOME.toFile()).inheritIO().start();
        int status = process.waitFor();
        if (status != 0) {
            throw new IOException("export_weights.py ended with status " + status);
        }
        try (InputStream in = Files.newInputStream(weights)) {
            String magic = new String(in.readNBytes(MAGIC.length()), StandardCharsets.US_ASCII);
            if (!magic.equals(MAGIC)) {
                throw new IOException(weights + " does not start with " + MAGIC);
            }
        }
        logger.info("wrote " + weights);
        return new WeightFile(weights, job.dataDir().resolve("tokenizer.json"));
    }
}
