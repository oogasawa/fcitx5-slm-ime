package com.github.oogasawa.slmime;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Logger;

/**
 * The kana-kanji model, loaded once: it converts a reading after the text before the cursor, and scores texts of a
 * reading, as the converter of version 2 does (engine/src/main/cpp/conversion/converter.cpp on main). The words of
 * the user dictionary that the reading holds are given to the model as hints.
 *
 * <p>It keeps the output of the encoder of the last source, and is used by one thread at a time; the server holds it
 * in an actor.</p>
 */
public final class KanjiModel implements AutoCloseable {

    private static final Logger log = Logger.getLogger(KanjiModel.class.getName());

    /** How many candidates of a bunsetsu from Anthy the model puts in order; the others follow in Anthy's order. */
    static final int MOST_SCORED = 20;

    private final CharTokenizer tokenizer;

    /** The token of '|', which the model writes between the bunsetsu. */
    private final int barId;

    private final KanjiTransformer transformer;

    /** The user dictionary; the file need not exist. */
    private final Path hintsTable;

    private DictionaryHints hints;

    /** The source of the last encoder run, and its output. */
    private List<Integer> encodedSource;

    private KanjiTransformer.Memory encodedMemory;

    /**
     * @param weights model.safetensors
     * @param tokenizerPath tokenizer.json
     * @param hintsTable the user dictionary; when it does not exist the model gets no hints
     * @throws IOException when the model or the tokenizer cannot be read; a dictionary that cannot be read only
     *                     leaves the model without hints
     */
    public KanjiModel(Path weights, Path tokenizerPath, Path hintsTable) throws IOException {
        tokenizer = CharTokenizer.load(tokenizerPath.toString());
        barId = tokenizer.encodeChars("|").get(0);
        transformer = KanjiTransformer.load(weights);
        this.hintsTable = hintsTable;
        try {
            hints = DictionaryHints.load(hintsTable);
        } catch (IOException e) {
            log.warning("The user dictionary gives no hints: " + e.getMessage());
            hints = DictionaryHints.none();
        }
        log.info("Model ready.");
    }

    @Override
    public void close() {
        if (encodedMemory != null) {
            encodedMemory.close();
        }
        transformer.close();
    }

    /** The output of the encoder for the source; the candidates of a bunsetsu are scored with the same source. */
    private KanjiTransformer.Memory encode(List<Integer> source) {
        if (source.equals(encodedSource)) {
            return encodedMemory;
        }
        KanjiTransformer.Memory memory = transformer.encode(source);
        if (encodedMemory != null) {
            encodedMemory.close();
        }
        encodedSource = List.copyOf(source);
        encodedMemory = memory;
        return memory;
    }

    /**
     * Reads the user dictionary again.
     *
     * @return the number of words that can be hints
     * @throws IOException when it cannot be read; the old words then stay
     */
    int reloadHints() throws IOException {
        hints = DictionaryHints.load(hintsTable);
        return hints.size();
    }

    /**
     * The log probability that the model writes each text, and nothing more, for the reading after the text before
     * the cursor. The first {@link #MOST_SCORED} texts are scored; the others get negative infinity, so that they
     * stay after the scored ones in their order. Null for a reading too long for one run: it is not scored.
     */
    double[] scores(String reading, String context, List<String> texts) {
        if (reading.codePointCount(0, reading.length()) > LongReading.LONGEST_PIECE) {
            return null;
        }
        double[] result = new double[texts.size()];
        Arrays.fill(result, Double.NEGATIVE_INFINITY);
        List<List<Integer>> ids = new ArrayList<>();
        for (String text : texts.subList(0, Math.min(texts.size(), MOST_SCORED))) {
            ids.add(tokenizer.encodeChars(text));
        }
        double[] scored = transformer.logProbabilities(
                encode(sourceIds(reading, context, hints.of(reading))), ids);
        System.arraycopy(scored, 0, result, 0, scored.length);
        return result;
    }

    /**
     * As many characters before the cursor as the model was trained to read, and no more characters in all than the
     * longest source it was trained with (its positions are that many and 4 more).
     */
    private List<Integer> sourceIds(String reading, String context, List<DictionaryHints.Hint> found) {
        ModelConfig config = transformer.config();
        return SourceIds.withHints(tokenizer, context, reading, config.contextChars(), found,
                Math.max(config.maxLen() - 4, 1));
    }

    /**
     * The model's conversion of the reading after the text before the cursor, with '|' between the bunsetsu. A
     * reading too long for one run is converted in pieces, each after the text before it and the conversion of the
     * pieces before it.
     */
    String translate(String input, String context) {
        int[] reading = input.codePoints().toArray();
        if (reading.length <= LongReading.LONGEST_PIECE) {
            return translatePiece(input, context);
        }
        StringBuilder answer = new StringBuilder();
        StringBuilder before = new StringBuilder(context == null ? "" : context);
        for (int start = 0; start < reading.length;) {
            int end = LongReading.pieceEnd(reading, start);
            String piece = new String(reading, start, end - start);
            String converted = ImeApi.covered(piece, translatePiece(piece, before.toString()));
            if (answer.length() > 0 && !converted.isEmpty()) {
                answer.append('|');
            }
            answer.append(converted);
            before.append(converted.replace("|", ""));
            start = end;
        }
        return answer.toString();
    }

    private String translatePiece(String input, String context) {
        List<DictionaryHints.Hint> found = hints.of(input);
        List<Integer> output = transformer.greedy(encode(sourceIds(input, context, found)),
                input.codePointCount(0, input.length()) + 1, barId);
        // The words the model could not copy from its hints are put in by rule
        return HintSubstitution.apply(input, tokenizer.decode(output), found);
    }
}
