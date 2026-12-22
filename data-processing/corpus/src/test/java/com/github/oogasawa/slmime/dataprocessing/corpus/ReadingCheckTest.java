package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link ReadingCheck}. */
class ReadingCheckTest {

    @TempDir
    Path dir;

    private Path wiki;
    private Path jmdict;

    @BeforeEach
    void dictionaries() throws IOException {
        wiki = dir.resolve("term_reading_dict.tsv");
        Files.writeString(wiki, "日本語\tにほんご\t\n");
        jmdict = dir.resolve("JMdict_e");
        Files.writeString(jmdict, "<entry>\n<keb>日本語</keb>\n<reb>にほんご</reb>\n</entry>\n");
    }

    @Test
    void anEmptyInputFileGivesAnAnnotatedFileWithoutTheWordNull() throws Exception {
        Path empty = dir.resolve("empty_pairs.tsv");
        Files.writeString(empty, "");
        ReadingCheck.main(new String[] {"check", wiki.toString(), jmdict.toString(), dir.resolve("out").toString(),
                empty.toString()});
        assertFalse(Files.readString(dir.resolve("out/annotated/empty_pairs.tsv")).contains("null"));
    }

    @Test
    void twoInputFilesWithTheSameNameAreRefusedInsteadOfOverwritingEachOther() throws Exception {
        Path a = Files.createDirectories(dir.resolve("a")).resolve("pairs.tsv");
        Path b = Files.createDirectories(dir.resolve("b")).resolve("pairs.tsv");
        String content = "hiragana\tkanji\tpage\tsource\nにほんご\t日本語\t1\tx\n";
        Files.writeString(a, content);
        Files.writeString(b, content);
        assertThrows(IllegalArgumentException.class, () -> ReadingCheck.main(new String[] {"check", wiki.toString(),
                jmdict.toString(), dir.resolve("out").toString(), a.toString(), b.toString()}));
    }
}
