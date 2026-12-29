package com.github.oogasawa.slmime.dataprocessing.plan.train;

import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

/**
 * A training job on a B200 node of the supercomputer, run through Slurm from {@code at022vm02}.
 *
 * <p>The job runs {@code train.py} of {@code ~/slm-ime-train/} with {@link TrainingSettings}. With one GPU it is run
 * by Python, with more by {@code torchrun}, one process per GPU (DistributedDataParallel). The training data and the
 * training-loss data are linked as {@code train.tsv} and {@code valid.tsv} into the data directory
 * {@code ~/slm-ime-train/data/<run name>/}, where {@code train.py} also writes the tokenizer it builds from the
 * training data. The checkpoints are written to {@code ~/slm-ime-train/checkpoints/<run name>/}: {@code best.pt}
 * (the lowest training loss), {@code last.pt} (to resume) and {@code epoch_NN.pt}. A job that ran out of time can be
 * submitted again; {@code train.py} resumes from {@code last.pt}.</p>
 *
 * @param runName  the name of the model, such as {@code strategy2-v2}
 * @param gpus     the number of GPUs
 * @param memory   the memory of the job, in the form of {@code sbatch --mem}, such as {@code 1750G}
 * @param time     the time limit of the job, in the form of {@code sbatch --time}, such as {@code 2-00:00:00}
 * @param settings the settings of the training
 */
public record B200TrainingJob(String runName, int gpus, String memory, String time, TrainingSettings settings) {

    /** The directory of {@code train.py}, its virtual environment and its checkpoints, on at022vm02. */
    public static final Path TRAIN_HOME = Path.of(System.getProperty("user.home"), "slm-ime-train");

    /** The Slurm partition and account of the B200 nodes; both have this name. */
    public static final String PARTITION = "b200";

    /** The B200 node that the earlier trainings used. */
    public static final String NODE = "b200-04";

    /**
     * The CPUs of the job, shared by the processes that tokenize the rows. A larger number lets more processes
     * tokenize at once and takes more of the node. Chosen by hand; no measurement is recorded.
     */
    public static final int CPUS = 32;

    /** The logger of the training jobs. */
    private static final Logger logger = Logger.getLogger(B200TrainingJob.class.getName());

    /**
     * Returns the ids of the Slurm jobs of the user that have the name of this run and are waiting or running.
     *
     * @return the job ids, empty when there is none
     * @throws IOException          if {@code squeue} cannot be run or fails; the answer is then not known
     * @throws InterruptedException if the waiting is interrupted
     */
    private List<String> activeJobs() throws IOException, InterruptedException {
        Process process = new ProcessBuilder(List.of("squeue", "--noheader", "--format=%i",
                "--user=" + System.getProperty("user.name"), "--name=" + runName))
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int status = process.waitFor();
        if (status != 0) {
            throw new IOException("squeue ended with status " + status + "; cannot tell whether a job named "
                    + runName + " exists");
        }
        return output.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
    }

    /**
     * Returns the checkpoint of the epoch with the lowest training loss, which the job writes.
     *
     * @return {@code ~/slm-ime-train/checkpoints/<run name>/best.pt}
     */
    public Checkpoint bestCheckpoint() {
        return new Checkpoint(TRAIN_HOME.resolve("checkpoints").resolve(runName).resolve("best.pt"));
    }

    /**
     * Checks that a link of the data directory, if it is there, points to the data the run is given now.
     * {@code train.py} keeps the tokenizer and {@code last.pt} of the previous run of the name, so different data
     * would be learned with the old tokenizer and from the old weights, or not learned at all.
     *
     * @param link   the link in the data directory
     * @param target the file the run is given
     * @throws IOException if {@code link} points to another file
     */
    static void checkSameData(Path link, Path target) throws IOException {
        if (!Files.isSymbolicLink(link)) {
            return;
        }
        Path previous = Files.readSymbolicLink(link);
        if (!previous.equals(target.toAbsolutePath())) {
            throw new IOException("The run was trained with other data: " + link + " points to " + previous
                    + ", not to " + target.toAbsolutePath() + ". Use a new run name, or remove the data directory"
                    + " and the checkpoint directory of the old run.");
        }
    }

    /**
     * Returns the data directory of the job, {@code ~/slm-ime-train/data/<run name>/}.
     *
     * @return the data directory
     */
    public Path dataDir() {
        return TRAIN_HOME.resolve("data").resolve(runName);
    }

    /**
     * Makes {@code link} a symbolic link to {@code target}, replacing a link that is there.
     *
     * @param link   the link to make
     * @param target the file it points to
     * @throws IOException if the link cannot be made, or {@code link} is there and is not a symbolic link
     */
    static void link(Path link, Path target) throws IOException {
        if (Files.isSymbolicLink(link)) {
            Files.delete(link);
        } else if (Files.exists(link)) {
            throw new IOException("Not a symbolic link, not replaced: " + link);
        }
        Files.createSymbolicLink(link, target.toAbsolutePath());
    }

    /**
     * Returns the job script.
     *
     * @return the text of the job script for {@code sbatch}
     */
    public String script() {
        String launch = gpus == 1 ? "venv/bin/python -u" : "venv/bin/torchrun --standalone --nproc_per_node=" + gpus;
        return "#!/bin/bash\n"
                + "#SBATCH --job-name=" + runName + "\n"
                + "#SBATCH --partition=" + PARTITION + "\n"
                + "#SBATCH --account=" + PARTITION + "\n"
                + "#SBATCH --nodelist=" + NODE + "\n"
                + "#SBATCH --gres=gpu:" + gpus + "\n"
                + "#SBATCH --cpus-per-task=" + CPUS + "\n"
                + "#SBATCH --mem=" + memory + "\n"
                + "#SBATCH --time=" + time + "\n"
                + "#SBATCH --output=" + TRAIN_HOME.resolve("jobs") + "/%x-%j.log\n"
                + "# Made by " + B200TrainingJob.class.getName() + "; do not edit, change the Java code.\n"
                + "set -euo pipefail\n"
                + "cd " + TRAIN_HOME + "\n"
                // with tf32, a batch of 1024 rows on one GPU ran out of memory with 34 GiB reserved but unallocated
                + "export PYTORCH_CUDA_ALLOC_CONF=expandable_segments:True\n"
                + "nvidia-smi --query-gpu=name,memory.total --format=csv,noheader\n"
                + "wc -l " + dataDir() + "/train.tsv " + dataDir() + "/valid.tsv\n"
                + launch + " train.py " + String.join(" ", settings.trainPyArguments(dataDir(), runName, gpus))
                + "\n";
    }

    /**
     * Links the training data and the training-loss data into the data directory, writes the job script to
     * {@code ~/slm-ime-train/jobs/<run name>.sbatch}, submits it with {@code sbatch --wait} and waits until the job
     * ends.
     *
     * @param training     the training data, context data with a heading line
     * @param trainingLoss the training-loss data, context data with a heading line
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if the files cannot be written, the run name was trained with other data, a job
     *                              of the name is waiting or running, or the job fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public Checkpoint submitAndWait(Path training, Path trainingLoss) throws IOException, InterruptedException {
        checkSameData(dataDir().resolve("train.tsv"), training);
        checkSameData(dataDir().resolve("valid.tsv"), trainingLoss);
        List<String> active = activeJobs();
        if (!active.isEmpty()) {
            throw new IOException("A job named " + runName + " is waiting or running (id " + String.join(", ", active)
                    + "); nothing was submitted.");
        }
        Files.createDirectories(dataDir());
        link(dataDir().resolve("train.tsv"), training);
        link(dataDir().resolve("valid.tsv"), trainingLoss);
        Path jobs = Files.createDirectories(TRAIN_HOME.resolve("jobs"));
        Path script = jobs.resolve(runName + ".sbatch");
        Files.writeString(script, script(), StandardCharsets.UTF_8);
        logger.info("Submitting " + script + " with " + gpus + " GPU(s)");
        Process process = new ProcessBuilder(List.of("sbatch", "--wait", script.toString())).inheritIO().start();
        int status = process.waitFor();
        if (status != 0) {
            throw new IOException("The training job " + runName + " ended with status " + status + "; see the log in "
                    + jobs);
        }
        return checkWritten(bestCheckpoint());
    }

    /**
     * Checks that a job wrote its checkpoint. {@code sbatch --wait} also ends with status 0 when the job was
     * cancelled while it waited, so the status alone does not tell that the job trained.
     *
     * @param checkpoint the checkpoint the job writes
     * @return {@code checkpoint}
     * @throws IOException if the file of {@code checkpoint} is not there
     */
    static Checkpoint checkWritten(Checkpoint checkpoint) throws IOException {
        if (!Files.isRegularFile(checkpoint.file())) {
            throw new IOException("The job ended without writing " + checkpoint.file()
                    + "; it may have been cancelled");
        }
        return checkpoint;
    }
}
