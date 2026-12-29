package com.github.oogasawa.slmime.dataprocessing.plan.train;

import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * A training job on h200-01, which is not a Slurm node: this program is run on h200-01 itself and runs
 * {@code train.py} as a child process on some of its GPUs.
 *
 * <p>The home directory of h200-01 is the same Lustre directory as that of at022vm02, so the data directory, the
 * checkpoints and the virtual environment are those of {@link B200TrainingJob} with the same run name, and the
 * evaluation that reads {@link B200TrainingJob#bestCheckpoint()} reads the checkpoint this job writes. A job that
 * stopped can be run again; {@code train.py} resumes from {@code last.pt}.</p>
 *
 * @param runName  the name of the model, such as {@code strategy3-v2}
 * @param gpuIds   the indices of the GPUs of h200-01 to use, such as {@code 0, 1, 2, 3}
 * @param settings the settings of the training
 */
public record H200TrainingJob(String runName, List<Integer> gpuIds, TrainingSettings settings) {

    /** The logger of the training jobs. */
    private static final Logger logger = Logger.getLogger(H200TrainingJob.class.getName());

    /**
     * Makes the job, keeping a copy of the GPU indices.
     *
     * @throws IllegalArgumentException if no GPU is given
     */
    public H200TrainingJob {
        if (gpuIds.isEmpty()) {
            throw new IllegalArgumentException("No GPU is given");
        }
        gpuIds = List.copyOf(gpuIds);
    }

    /**
     * Returns the job of the same run on a B200 node, which shares the data directory and the checkpoints.
     *
     * @return the job with the same name and settings
     */
    private B200TrainingJob sameRun() {
        return new B200TrainingJob(runName, gpuIds.size(), "0", "0", settings);
    }

    /**
     * Returns the checkpoint of the epoch with the lowest training loss, which the job writes.
     *
     * @return {@code ~/slm-ime-train/checkpoints/<run name>/best.pt}
     */
    public Checkpoint bestCheckpoint() {
        return sameRun().bestCheckpoint();
    }

    /**
     * Returns the job script.
     *
     * @return the text of the shell script that runs {@code train.py} on the GPUs of {@link #gpuIds()}
     */
    public String script() {
        int gpus = gpuIds.size();
        String launch = gpus == 1 ? "venv/bin/python -u" : "venv/bin/torchrun --standalone --nproc_per_node=" + gpus;
        Path dataDir = sameRun().dataDir();
        return "#!/bin/bash\n"
                + "# Made by " + H200TrainingJob.class.getName() + "; do not edit, change the Java code.\n"
                + "set -euo pipefail\n"
                + "cd " + B200TrainingJob.TRAIN_HOME + "\n"
                + "export CUDA_VISIBLE_DEVICES="
                + gpuIds.stream().map(String::valueOf).collect(Collectors.joining(",")) + "\n"
                + "export PYTORCH_CUDA_ALLOC_CONF=expandable_segments:True\n"
                + "nvidia-smi --query-gpu=index,name,memory.total --format=csv,noheader -i \"$CUDA_VISIBLE_DEVICES\"\n"
                + "wc -l " + dataDir + "/train.tsv " + dataDir + "/valid.tsv\n"
                + launch + " train.py " + String.join(" ", settings.trainPyArguments(dataDir, runName, gpus))
                + "\n";
    }

    /**
     * Links the training data and the training-loss data into the data directory, writes the job script to
     * {@code ~/slm-ime-train/jobs/<run name>.h200.sh}, runs it with its output in
     * {@code ~/slm-ime-train/jobs/<run name>-h200.log}, and waits until it ends. A lock on
     * {@code ~/slm-ime-train/jobs/<run name>.lock} keeps two jobs of the name from running at once on the machine.
     *
     * @param training     the training data, context data with a heading line
     * @param trainingLoss the training-loss data, context data with a heading line
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the files cannot be written, the run name was trained with other data, a job
     *                              of the name is running, or the job fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public Checkpoint runAndWait(Path training, Path trainingLoss) throws IOException, InterruptedException {
        Path dataDir = sameRun().dataDir();
        B200TrainingJob.checkSameData(dataDir.resolve("train.tsv"), training);
        B200TrainingJob.checkSameData(dataDir.resolve("valid.tsv"), trainingLoss);
        Path jobs = Files.createDirectories(B200TrainingJob.TRAIN_HOME.resolve("jobs"));
        try (FileChannel channel = FileChannel.open(jobs.resolve(runName + ".lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) {
                throw new IOException("A job named " + runName + " is running (" + jobs.resolve(runName + ".lock")
                        + " is locked); nothing was started.");
            }
            Files.createDirectories(dataDir);
            B200TrainingJob.link(dataDir.resolve("train.tsv"), training);
            B200TrainingJob.link(dataDir.resolve("valid.tsv"), trainingLoss);
            Path script = jobs.resolve(runName + ".h200.sh");
            Files.writeString(script, script(), StandardCharsets.UTF_8);
            Path log = jobs.resolve(runName + "-h200.log");
            logger.info("Running " + script + " on GPU(s) " + gpuIds + "; output in " + log);
            Process process = new ProcessBuilder(List.of("bash", script.toString()))
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
            int status = process.waitFor();
            if (status != 0) {
                throw new IOException("The training job " + runName + " ended with status " + status + "; see " + log);
            }
        }
        return bestCheckpoint();
    }
}
