package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.data.ReadingDictionaries;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The places of the dictionaries that fix the readings of the bunsetsu data; nothing else decides them. The
 * dictionaries are shared by the data sets of every origin, so they are not under {@code ROOT/wikipedia/}.
 * <pre>
 * ROOT/dictionaries/          DictionaryLayout
 * ├── kanjidic2.xml.gz        kanjidic()
 * ├── jmdict_pairs.tsv        jmdict()
 * ├── system_full.dic         sudachiDict()
 * ├── hard_words2b_jmed.tsv   hardWords()
 * └── common_words3.tsv       commonWords()
 * </pre>
 */
public final class DictionaryLayout {

    /** The directory {@code ROOT/dictionaries/}. */
    public final Path dir;

    /**
     * Creates the places of the dictionaries under {@link WikipediaDataLayout#DEFAULT_ROOT}.
     */
    public DictionaryLayout() {
        this(WikipediaDataLayout.DEFAULT_ROOT);
    }

    /**
     * Creates the places of the dictionaries under a root.
     *
     * @param root the directory that has {@code dictionaries/} in it
     */
    public DictionaryLayout(Path root) {
        this.dir = root.resolve("dictionaries");
    }

    /**
     * Returns the path of KANJIDIC2, which has the readings of each kanji.
     *
     * @return {@code ROOT/dictionaries/kanjidic2.xml.gz}
     */
    public Path kanjidic() {
        return dir.resolve("kanjidic2.xml.gz");
    }

    /**
     * Returns the path of the readings of the words of JMdict and JMnedict, one {@code reading<TAB>word} per line.
     *
     * @return {@code ROOT/dictionaries/jmdict_pairs.tsv}
     */
    public Path jmdict() {
        return dir.resolve("jmdict_pairs.tsv");
    }

    /**
     * Returns the path of the system dictionary of {@code sudachidict_full}.
     *
     * @return {@code ROOT/dictionaries/system_full.dic}
     */
    public Path sudachiDict() {
        return dir.resolve("system_full.dic");
    }

    /**
     * Returns the path of the table of hard words that the dictionary hints are made of, one
     * {@code reading<TAB>word...} per line.
     *
     * @return {@code ROOT/dictionaries/hard_words2b_jmed.tsv}
     */
    public Path hardWords() {
        return dir.resolve("hard_words2b_jmed.tsv");
    }

    /**
     * Returns the path of the table of common words that the hints like the user's choices are made of, one
     * {@code reading<TAB>word<TAB>entry} per line.
     *
     * @return {@code ROOT/dictionaries/common_words3.tsv}
     */
    public Path commonWords() {
        return dir.resolve("common_words3.tsv");
    }

    /**
     * Returns the three dictionaries as the data set that step 5 of a strategy takes.
     *
     * @return the dictionaries at {@link #kanjidic()}, {@link #jmdict()} and {@link #sudachiDict()}
     */
    public ReadingDictionaries readingDictionaries() {
        return new ReadingDictionaries(kanjidic(), jmdict(), sudachiDict());
    }

    /**
     * Makes sure that the three dictionaries are in {@link #dir}, and downloads only the ones that are not there.
     *
     * @return the dictionaries at {@link #kanjidic()}, {@link #jmdict()} and {@link #sudachiDict()}
     * @throws IOException          if a download fails, a server does not answer 200, or a file is broken
     * @throws InterruptedException if a download is interrupted
     * @see ReadingDictionaries#ensureAt(Path, Path, Path)
     */
    public ReadingDictionaries ensureReadingDictionaries() throws IOException, InterruptedException {
        return ReadingDictionaries.ensureAt(kanjidic(), jmdict(), sudachiDict());
    }
}
