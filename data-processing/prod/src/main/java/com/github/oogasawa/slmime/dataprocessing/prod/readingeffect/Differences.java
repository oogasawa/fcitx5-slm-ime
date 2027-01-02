package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Counts how often the readings of Gemma and Qwen differ in a table, character by character. Sentences in which a
 * reading is empty or cannot be cut like the text are counted apart.
 */
public final class Differences {

    static final String HEADER = "table\tsentences\tempty\tbunsetsu\tdiffering bunsetsu\t%\tdiffering sentences\t%";

    private Differences() {
    }

    /** Prints the counts of each table. */
    public static void print(List<Path> tables) throws IOException {
        System.out.println(HEADER);
        for (Path table : tables) {
            System.out.println(table.getFileName() + "\t" + count(Sentence.readTable(table)));
        }
    }

    static String count(List<Sentence> sentences) {
        long empty = 0;
        long bunsetsu = 0;
        long differing = 0;
        long differingSentences = 0;
        for (Sentence s : sentences) {
            if (!s.aligned()) {
                empty++;
                continue;
            }
            int here = 0;
            for (int i = 0; i < s.text().size(); i++) {
                if (!s.gemma().part(i).equals(s.qwen().part(i))) {
                    here++;
                }
            }
            bunsetsu += s.text().size();
            differing += here;
            differingSentences += here > 0 ? 1 : 0;
        }
        long read = sentences.size() - empty;
        return String.format(Locale.ROOT, "%d\t%d\t%d\t%d\t%.2f\t%d\t%.2f", sentences.size(), empty, bunsetsu,
                differing, 100.0 * differing / Math.max(1, bunsetsu), differingSentences,
                100.0 * differingSentences / Math.max(1, read));
    }
}
