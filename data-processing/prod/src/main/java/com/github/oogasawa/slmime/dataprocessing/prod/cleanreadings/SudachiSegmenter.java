package com.github.oogasawa.slmime.dataprocessing.prod.cleanreadings;

import com.worksap.nlp.sudachi.Config;
import com.worksap.nlp.sudachi.Dictionary;
import com.worksap.nlp.sudachi.DictionaryFactory;
import com.worksap.nlp.sudachi.Morpheme;
import com.worksap.nlp.sudachi.Tokenizer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Sudachi (Java 0.8.2) in split mode C with the default settings of the jar, which equal those of SudachiPy 0.7.0
 * (same plugins, same char.def, unk.def and rewrite.def). The system dictionary is the {@code system.dic} of
 * sudachidict_full 20261015 (only Sudachi Java 0.8.x reads this format; 0.7.5 says "invalid dictionary").
 */
public final class SudachiSegmenter implements Segmenter, AutoCloseable {

    /** The system dictionary, closed by {@link #close()}. */
    private final Dictionary dictionary;
    /** The segmenter that this object delegates to. */
    private final Segmenter segmenter;

    /** Makes a segmenter on a loaded dictionary. */
    private SudachiSegmenter(Dictionary dictionary) {
        this.dictionary = dictionary;
        this.segmenter = new Recovering(dictionary);
    }

    /** Loads the system dictionary once; call {@link #newSegmenter()} per thread. */
    public static final class Loaded implements AutoCloseable {
        /** The loaded system dictionary. */
        private final Dictionary dictionary;

        /**
         * Loads the system dictionary.
         *
         * @param systemDict the {@code system.dic} file
         * @throws IOException if the dictionary cannot be read
         */
        public Loaded(Path systemDict) throws IOException {
            Config config = Config.defaultConfig().systemDictionary(systemDict);
            this.dictionary = new DictionaryFactory().create(config);
        }

        /**
         * A segmenter for one thread (a Sudachi tokenizer is not thread-safe).
         *
         * @return a new segmenter on the loaded dictionary
         */
        public Segmenter newSegmenter() {
            return new Recovering(dictionary);
        }

        @Override
        public void close() throws Exception {
            dictionary.close();
        }
    }

    /**
     * A tokenizer that is replaced after it throws: Sudachi 0.8.2 keeps the lattice of a failed sentence
     * ("EOS isn't connected to BOS", e.g. on "( ˘ω˘ )") and gives wrong words for the next sentence.
     */
    private static final class Recovering implements Segmenter {
        /** The dictionary the tokenizer is made from. */
        private final Dictionary dictionary;
        /** The current tokenizer. */
        private Tokenizer tokenizer;

        /** Makes a segmenter with a fresh tokenizer of the dictionary. */
        Recovering(Dictionary dictionary) {
            this.dictionary = dictionary;
            this.tokenizer = dictionary.create();
        }

        @Override
        public List<Token> tokenize(String sentence) {
            try {
                return convert(tokenizer.tokenize(Tokenizer.SplitMode.C, sentence));
            } catch (RuntimeException e) {
                tokenizer = dictionary.create();
                throw e;
            }
        }
    }

    /** Converts Sudachi morphemes to {@link Token}s. */
    private static List<Token> convert(List<Morpheme> morphemes) {
        List<Token> tokens = new ArrayList<>(morphemes.size());
        for (Morpheme m : morphemes) {
            tokens.add(new Token(m.begin(), m.end(), m.surface(), m.readingForm()));
        }
        return tokens;
    }

    /**
     * Loads a system dictionary and makes a segmenter that closes it when closed.
     *
     * @param systemDict the {@code system.dic} file
     * @return the segmenter
     * @throws IOException if the dictionary cannot be read
     */
    public static SudachiSegmenter open(Path systemDict) throws IOException {
        return new SudachiSegmenter(new Loaded(systemDict).dictionary);
    }

    @Override
    public List<Token> tokenize(String sentence) {
        return segmenter.tokenize(sentence);
    }

    @Override
    public void close() throws Exception {
        dictionary.close();
    }
}
