package com.github.oogasawa.slmime.dataprocessing.plan.train;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The settings of the training that the models of strategy 1 and strategy 2 share, so that the two models differ only
 * in their data.
 *
 * <p>The values are those of the earlier training of {@code u1to10} on B200 ({@code train_units.sbatch} with
 * {@code TRAIN_EXTRA="--amp tf32"}): 8 epochs, 1,024 rows per step over all GPUs, learning rate 0.001, a model of
 * {@code d_model} 512 with 8 heads, 6 encoder and 6 decoder layers, a feed-forward size of 2,048, dropout 0.1 and rows
 * of at most 192 tokens. The arithmetic is TF32, because bf16 diverged in the training of units 1 to 3.</p>
 *
 * @param epochs          the number of epochs
 * @param batchSize       the rows of one step, over all GPUs; each GPU takes {@code batchSize / gpus} of them
 * @param learningRate    the learning rate
 * @param dModel          the width of the model
 * @param heads           the number of attention heads
 * @param encoderLayers   the number of encoder layers
 * @param decoderLayers   the number of decoder layers
 * @param feedForward     the size of the feed-forward layers
 * @param dropout         the dropout rate
 * @param maxLength       the most tokens of a row
 * @param amp             the arithmetic of {@code train.py}: {@code tf32}, {@code bf16} or {@code none}
 * @param tokenizeWorkers the processes that tokenize the rows, over all GPUs; each GPU gets
 *                        {@code tokenizeWorkers / gpus} of them, so that the memory does not grow with the GPUs
 */
public record TrainingSettings(int epochs, int batchSize, String learningRate, int dModel, int heads,
        int encoderLayers, int decoderLayers, int feedForward, String dropout, int maxLength, String amp,
        int tokenizeWorkers) {

    /**
     * The settings of the models of strategy 1 and strategy 2: the values of the earlier training of {@code u1to10}
     * that the description of this record gives. Only {@code tokenizeWorkers}, 24, is not from that training; it is
     * chosen by hand and no measurement is recorded.
     */
    public static final TrainingSettings SHARED =
            new TrainingSettings(8, 1024, "0.001", 512, 8, 6, 6, 2048, "0.1", 192, "tf32", 24);

    /**
     * Returns the arguments of {@code train.py} for these settings.
     *
     * @param dataDir the directory that has {@code train.tsv} and {@code valid.tsv}; {@code train.py} writes
     *                {@code tokenizer.json} there if it is not there
     * @param runName the name of the model; the checkpoints are written to {@code checkpoints/<runName>/}
     * @param gpus    the number of GPUs, which must divide {@link #batchSize()} and {@link #tokenizeWorkers()}
     * @return the arguments, without {@code train.py} itself
     * @throws IllegalArgumentException if {@code gpus} does not divide the batch size or the tokenizing processes
     */
    public List<String> trainPyArguments(Path dataDir, String runName, int gpus) {
        if (gpus < 1 || batchSize % gpus != 0 || tokenizeWorkers % gpus != 0) {
            throw new IllegalArgumentException("The batch size " + batchSize + " and the " + tokenizeWorkers
                    + " tokenizing processes cannot be shared by " + gpus + " GPUs");
        }
        List<String> args = new ArrayList<>();
        args.addAll(List.of("--data-dir", dataDir.toString(), "--run-name", runName));
        args.addAll(List.of("--epochs", Integer.toString(epochs), "--batch-size", Integer.toString(batchSize)));
        args.addAll(List.of("--lr", learningRate, "--num-workers", Integer.toString(tokenizeWorkers / gpus)));
        args.addAll(List.of("--d-model", Integer.toString(dModel), "--nhead", Integer.toString(heads)));
        args.addAll(List.of("--enc-layers", Integer.toString(encoderLayers)));
        args.addAll(List.of("--dec-layers", Integer.toString(decoderLayers)));
        args.addAll(List.of("--d-ff", Integer.toString(feedForward), "--dropout", dropout));
        args.addAll(List.of("--max-len", Integer.toString(maxLength), "--amp", amp));
        return args;
    }
}
