package com.github.oogasawa.slmime.dataprocessing.prod.readingeffect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EffectCommandsTest {

    private static Sentence sentence(int number, String gemma, String qwen) {
        return new Sentence(number, List.of("市場の", "人"), Sentence.Reading.of(gemma, 2), Sentence.Reading.of(qwen, 2));
    }

    @Test
    void tablesAreReadBackAndCounted(@TempDir Path dir) throws IOException {
        List<Sentence> sentences = List.of(sentence(1, "いちばの|ひと", "しじょうの|ひと"), sentence(2, "", "いちばの|ひと"));
        Sentence.writeTable(dir.resolve("t.tsv"), sentences);
        List<Sentence> back = Sentence.readTable(dir.resolve("t.tsv"));
        assertEquals(sentences.get(0).rows(), back.get(0).rows());
        assertEquals(sentences.get(1).rows(), back.get(1).rows());
        assertEquals("2\t1\t2\t1\t50.00\t1\t100.00", Differences.count(back));
    }

    @Test
    void verdictsGoToEveryTableThatHasTheReading(@TempDir Path dir) throws IOException {
        for (int stage = 0; stage < 5; stage++) {
            Sentence.writeTable(dir.resolve(EffectTables.STAGES.get(stage) + "-w.tsv"),
                    List.of(sentence(1, stage == 0 ? "イチバノ|ひと" : "いちばの|ひと", "しじょうの|ひと")));
        }
        Path out = dir.resolve("sample");
        Sample.draw(dir, out, 1, 1, List.of("w"));
        List<String> key = Files.readAllLines(out.resolve("key.tsv"));
        // katakana and hiragana are one reading to judge
        assertEquals(3, key.size());
        String wrong = key.stream().filter(l -> l.endsWith("\tしじょうの")).findFirst().orElseThrow().split("\t")[4];
        Path answers = Files.write(dir.resolve("a.txt"), List.of("1 1" + wrong));
        Sample.judge(out, List.of(answers));
        List<String> judged = Files.readAllLines(out.resolve("600-sentences.tsv"));
        List<String> verdicts = new ArrayList<>();
        for (String line : judged.subList(1, judged.size())) {
            String[] c = line.split("\t", -1);
            verdicts.add(c[2] + c[5] + " " + c[11] + c[12] + c[13] + c[14] + c[15]);
        }
        assertEquals(List.of("1gemma 11111", "1qwen 00000", "2gemma 11111", "2qwen 11111"), verdicts);
        Score.print(out.resolve("600-sentences.tsv"), out.resolve("changes.tsv"));
        assertEquals(1, Files.readAllLines(out.resolve("changes.tsv")).size());
        assertThrows(IOException.class, () -> Sample.judge(out, List.of()));
        Path bad = Files.write(dir.resolve("b.txt"), List.of("1 9a"));
        assertThrows(IOException.class, () -> Sample.judge(out, List.of(bad)));
    }
}
