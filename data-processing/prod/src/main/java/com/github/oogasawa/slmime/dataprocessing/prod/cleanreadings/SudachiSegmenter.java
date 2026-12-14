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

    private final Dictionary dictionary;
    private final Tokenizer tokenizer;

    private SudachiSegmenter(Dictionary dictionary) {
        this.dictionary = dictionary;
        this.tokenizer = dictionary.create();
    }

    /** Loads the system dictionary once; call {@link #newSegmenter()} per thread. */
    public static final class Loaded implements AutoCloseable {
        private final Dictionary dictionary;

        public Loaded(Path systemDict) throws IOException {
            Config config = Config.defaultConfig().systemDictionary(systemDict);
            this.dictionary = new DictionaryFactory().create(config);
        }

        /** A tokenizer for one thread (a Sudachi tokenizer is not thread-safe). */
        public Segmenter newSegmenter() {
            Tokenizer tokenizer = dictionary.create();
            return sentence -> convert(tokenizer.tokenize(Tokenizer.SplitMode.C, sentence));
        }

        @Override
        public void close() throws Exception {
            dictionary.close();
        }
    }

    private static List<Token> convert(List<Morpheme> morphemes) {
        List<Token> tokens = new ArrayList<>(morphemes.size());
        for (Morpheme m : morphemes) {
            tokens.add(new Token(m.begin(), m.end(), m.surface(), m.readingForm()));
        }
        return tokens;
    }

    public static SudachiSegmenter open(Path systemDict) throws IOException {
        return new SudachiSegmenter(new Loaded(systemDict).dictionary);
    }

    @Override
    public List<Token> tokenize(String sentence) {
        return convert(tokenizer.tokenize(Tokenizer.SplitMode.C, sentence));
    }

    @Override
    public void close() throws Exception {
        dictionary.close();
    }
}
