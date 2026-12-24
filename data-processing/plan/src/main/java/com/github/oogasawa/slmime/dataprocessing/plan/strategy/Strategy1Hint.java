package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.data.Checkpoint;
import com.github.oogasawa.slmime.dataprocessing.plan.ops.HintRows;
import com.github.oogasawa.slmime.dataprocessing.plan.train.TrainingSettings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * The model {@value #RUN_NAME} of strategy 1: the data of {@code strategy1-v2} with dictionary hints, trained on the
 * GPU of one computer (a RTX 4080 of 16 GB) with the hints of the engine of version 4.
 *
 * <p>The hints are those of {@link HintRows#answerAware}: the words of the dictionary that the answer has, and for
 * about a tenth of the hinted rows one wrong word that the engine would offer for the reading and the answer does not
 * have, so that the model learns not to believe every hint it is given. The limits are those of the engine: a reading
 * of at least 5 kana, a word of at least 3 characters, at most 10 hints.</p>
 *
 * <p>The files are kept under a root such as {@code ~/kkime_termdict}: the input {@code strategy1/train.tsv},
 * {@code strategy1/valid.tsv} and {@code strategy1/tokenizer.json}, the dictionary
 * {@code dictionaries/hard_words2b_jmed.tsv} ({@link DictionaryLayout#hardWords()}), and the output
 * {@code strategy1/hint/}.</p>
 */
public final class Strategy1Hint {

    /** The name of the model of version 4 of strategy 1, trained with dictionary hints. */
    public static final String RUN_NAME = "strategy1-v4";

    /**
     * The shortest reading of a hint, in kana: the limit of the engine of version 4 ({@code kShortestReading}, 5 since
     * commit 953e832 of 2026-12-22).
     */
    public static final int SHORTEST = 5;

    /** The fewest characters of a hinted word: the limit of the engine of version 4 ({@code kFewestWordChars}). */
    public static final int FEWEST_CHARS = 3;

    /**
     * The most hints in a row: the limit of the engine of version 4 ({@code kMostHints}, 10 since commit 51961b3 of
     * 2026-12-22).
     */
    public static final int MOST = 10;

    /** The longest source, in characters; the same as the {@code max-len} of {@link TrainingSettings#SHARED}. */
    public static final int MAX_LEN = 192;

    /**
     * The share of the hinted rows, in percent, chosen to get one wrong hint. About a quarter of the hinted rows of
     * {@code strategy1-v2} have a word to give (26.11% of the training rows), so about a tenth of them get one.
     */
    public static final int WRONG_PERCENT = 38;

    /** The number of threads that make hints; the computer has 16 cores and is used by others. */
    public static final int WORKERS = 8;

    /**
     * The number of parts in which the rows of one step are computed ({@code --accum-steps}): the 1,024 rows of a step
     * in parts of 128 rows, which the GPU of 16 GB takes.
     */
    public static final int ACCUM_STEPS = 8;

    /**
     * The steps between two writings of {@code last.pt}, from which a stopped run goes on.
     * Chosen by hand; no measurement is recorded.
     */
    public static final int SAVE_EVERY_STEPS = 500;

    /**
     * The settings of {@link TrainingSettings#SHARED}, but the arithmetic is bf16, which is fast on the RTX 4080. A
     * step has the same 1,024 rows; {@code train.py} computes them in {@link #ACCUM_STEPS} parts of 128 rows, which
     * the GPU of 16 GB takes.
     */
    public static final TrainingSettings SETTINGS =
            new TrainingSettings(8, 1024, "0.001", 512, 8, 6, 6, 2048, "0.1", 192, "bf16", 8);

    /** The logger of the hint data and the training of version 4. */
    private static final Logger logger = Logger.getLogger(Strategy1Hint.class.getName());

    /** No instance is made; every member is static. */
    private Strategy1Hint() {
    }

    /**
     * Puts the hints in the training data and the training-loss data of {@code strategy1-v2}, and copies the
     * tokenizer. The input files are not changed.
     *
     * @param root the root of the files
     * @return the numbers of rows written, in the order training, training-loss
     * @throws IOException if a file cannot be read or written
     */
    public static List<HintRows.Counts> hintData(Path root) throws IOException {
        Path in = root.resolve("strategy1");
        Path out = Files.createDirectories(hintDir(root));
        HintRows rows = HintRows.answerAware(
                HintRows.loadHardWords(new DictionaryLayout(root).hardWords(), FEWEST_CHARS),
                SHORTEST, MOST, MAX_LEN, WRONG_PERCENT);
        List<HintRows.Counts> counts = new ArrayList<>();
        counts.add(rows.convertFile(in.resolve("train.tsv"), out.resolve("train.tsv"), true, WORKERS));
        counts.add(rows.convertFile(in.resolve("valid.tsv"), out.resolve("valid.tsv"), true, WORKERS));
        Files.copy(in.resolve("tokenizer.json"), out.resolve("tokenizer.json"), StandardCopyOption.REPLACE_EXISTING);
        return counts;
    }

    /**
     * Returns the directory of the hint data.
     *
     * @param root the root of the files
     * @return {@code ROOT/strategy1/hint/}
     */
    private static Path hintDir(Path root) {
        return root.resolve("strategy1").resolve("hint");
    }

    /**
     * Trains {@value #RUN_NAME} on the hint data with {@code train.py} of {@code trainDir}, run by the Python of
     * {@code trainDir/venv} if there is one, and waits until it ends. A run that was stopped is resumed by running
     * this again, as {@code train.py} resumes from {@code last.pt}.
     *
     * @param root     the root of the files
     * @param trainDir the directory of {@code train.py}
     * @return the checkpoint of the epoch with the lowest training loss
     * @throws IOException          if {@code train.py} cannot be run or fails
     * @throws InterruptedException if the waiting is interrupted
     */
    public static Checkpoint train(Path root, Path trainDir) throws IOException, InterruptedException {
        Path venv = trainDir.resolve("venv").resolve("bin").resolve("python");
        List<String> command = new ArrayList<>(List.of(Files.exists(venv) ? venv.toString() : "python3", "-u",
                "train.py"));
        command.addAll(trainPyArguments(root, trainDir));
        logger.info("Running " + String.join(" ", command));
        Process process = new ProcessBuilder(command).directory(trainDir.toFile()).inheritIO().start();
        int status = process.waitFor();
        if (status != 0) {
            throw new IOException("train.py of " + RUN_NAME + " ended with status " + status);
        }
        return new Checkpoint(trainDir.resolve("checkpoints").resolve(RUN_NAME).resolve("best.pt"));
    }

    /**
     * Returns the arguments of {@code train.py} for the training on the hint data.
     *
     * @param root     the root of the files
     * @param trainDir the directory of {@code train.py}, where the checkpoints are written
     * @return the arguments, without {@code train.py} itself
     */
    public static List<String> trainPyArguments(Path root, Path trainDir) {
        List<String> args = new ArrayList<>(SETTINGS.trainPyArguments(hintDir(root), RUN_NAME, 1));
        args.addAll(List.of("--accum-steps", Integer.toString(ACCUM_STEPS)));
        args.addAll(List.of("--save-every-steps", Integer.toString(SAVE_EVERY_STEPS)));
        args.addAll(List.of("--checkpoint-dir", trainDir.resolve("checkpoints").toString()));
        return args;
    }
}
