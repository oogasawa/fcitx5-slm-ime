package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.data.DictFixedBunsetsuChunks;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitContextDataAB;
import com.github.oogasawa.slmime.dataprocessing.plan.data.SplitDictFixedBunsetsuAB;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import com.github.oogasawa.slmime.dataprocessing.prod.buildcontextdata.ContextDataBuilder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks the places of the data of strategy 3 and the split of step 4, on small data. */
class Strategy3Test {

    @TempDir
    Path root;

    private static String pairsName(int n) {
        return String.format(Locale.ROOT, "strategy3-wiki_%07d_pairs.tsv", n);
    }

    @Test
    void filesOfStrategy3HaveNoIncrementInTheirNames() {
        WikipediaDataLayout wiki = new WikipediaDataLayout(Path.of("/r"));
        assertEquals(Path.of("/r/wikipedia/4-dict-fixed-bunsetsu/strategy3-train.tsv"),
                wiki.dictFixedBunsetsu.file(Strategy.STRATEGY3, Purpose.TRAIN));
        assertEquals(Path.of("/r/wikipedia/5-context/strategy3-valid.tsv"),
                wiki.context.file(Strategy.STRATEGY3, Purpose.VALID));
        assertEquals(Path.of("/r/wikipedia/3-bunsetsu/strategy3-wiki_0000010_pairs.tsv"),
                wiki.bunsetsu.chunk(Strategy.STRATEGY3, 10));
        assertThrows(IllegalArgumentException.class, () -> wiki.context.file(Strategy.STRATEGY3, Purpose.EVAL));
    }

    @Test
    void step1ListsEveryChunkNotOnlyOneFifth() throws IOException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        Files.createDirectories(wiki.pairIntermediate.dir);
        for (int n = 0; n < 12; n++) {
            Files.writeString(wiki.pairIntermediate.chunk(n), "hiragana\tkanji\tpage\n");
        }
        Files.writeString(wiki.pairIntermediate.dir.resolve("notes.txt"), "x");
        assertEquals(12, new Strategy3(root, null).step1().chunks().size());
    }

    @Test
    void purposeFollowsTheCrc32RuleAndTestAChunksAreLeftOut() {
        Set<String> testAChunks = Set.of("wiki_0000001.tsv");
        assertEquals(Purpose.EVAL, Strategy3.purposeOf(Path.of("/x/" + pairsName(1)), testAChunks));
        int valid = 0;
        for (int n = 2; n < 1000; n++) {
            Purpose purpose = Strategy3.purposeOf(Path.of("/x/" + pairsName(n)), testAChunks);
            boolean crcZero = ContextDataBuilder.crc32(String.format(Locale.ROOT, "wiki_%07d_pairs.tsv", n)) % 100 == 0;
            assertEquals(crcZero ? Purpose.VALID : Purpose.TRAIN, purpose);
            if (crcZero) {
                valid++;
            }
        }
        assertTrue(valid > 0 && valid < 40, "valid chunks of 998: " + valid);
        assertThrows(IllegalArgumentException.class,
                () -> Strategy3.purposeOf(Path.of("/x/strategy1-wiki_0000002_pairs.tsv"), testAChunks));
    }

    @Test
    void step4DropsTestChunksAndBenchmarkSentencesAndWritesOneFileEach() throws IOException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        Files.createDirectories(wiki.dictFixedBunsetsu.dir);
        List<Path> chunks = new ArrayList<>();
        for (int n = 0; n < 300; n++) {
            Path chunk = wiki.dictFixedBunsetsu.dir.resolve(pairsName(n));
            Files.writeString(chunk, "hiragana\tkanji\tpage\tsource\n"
                    + "あ|い\t亜|胃\t1\twiki_" + String.format("%07d", n) + ".tsv\n"
                    + "う|え\t鵜|絵" + n + "\t1\twiki_" + String.format("%07d", n) + ".tsv\n",
                    StandardCharsets.UTF_8);
            chunks.add(chunk);
        }
        Path testA = root.resolve("test-A.tsv");
        Files.writeString(testA, "hiragana\tkanji\tpage\tsource\nか|き\t蚊|木\t1\twiki_0000001.tsv\n"
                + "う|え\t鵜|絵7\t1\twiki_0000001.tsv\n");
        Path testB = root.resolve("test-B.tsv");
        Files.writeString(testB, "hiragana\tkanji\tpage\tsource\nう|え\t鵜|絵9\t1\tfw_0900001.tsv\n");

        SplitDictFixedBunsetsuAB split = new Strategy3(root, null).step4(new DictFixedBunsetsuChunks(chunks), testA, testB);

        assertEquals(wiki.dictFixedBunsetsu.dir.resolve("strategy3-train.tsv"), split.training());
        assertEquals(wiki.dictFixedBunsetsu.dir.resolve("strategy3-valid.tsv"), split.trainingLoss());
        List<String> train = Files.readAllLines(split.training());
        List<String> valid = Files.readAllLines(split.trainingLoss());
        assertEquals("hiragana\tkanji\tpage\tsource", train.get(0));
        assertFalse(train.stream().anyMatch(l -> l.contains("wiki_0000001.tsv")), "test-A chunk is left out");
        assertFalse(train.stream().anyMatch(l -> l.contains("\t鵜|絵9\t")), "a sentence of test-B is dropped");
        assertFalse(valid.stream().anyMatch(l -> l.contains("\t鵜|絵7\t") || l.contains("\t鵜|絵9\t")));
        // 299 chunks (not test-A's), 2 rows each, minus the sentences dropped for 鵜|絵7 and 鵜|絵9.
        long expected = 299 * 2 - 2;
        assertEquals(expected, (train.size() - 1) + (valid.size() - 1));
        assertTrue(valid.size() > 1, "some chunk is a training-loss chunk");
    }

    @Test
    void usageListsTheCommandsOfStrategy3() throws IOException, InterruptedException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertEquals(0, StrategyMain.run(new String[] {"help"}, new PrintStream(bytes, true, StandardCharsets.UTF_8)));
        String usage = bytes.toString(StandardCharsets.UTF_8);
        for (String command : List.of("strategy3-pairs", "strategy3-dict", "strategy3-data", "strategy3-train",
                "strategy3-eval")) {
            assertTrue(usage.contains(command), command);
        }
    }

    @Test
    void hintDataKeepsEveryRowAndHintsOnlyWordsOfTheAnswer() throws IOException {
        WikipediaDataLayout wiki = new WikipediaDataLayout(root);
        Path hardWords = new DictionaryLayout(root).hardWords();
        Files.createDirectories(hardWords.getParent());
        Files.writeString(hardWords, "かんじへんかん\t漢字変換\nかんじへんかん\t感じ返還\n", StandardCharsets.UTF_8);
        Files.createDirectories(wiki.context.dir);
        String sep = "\u001f";
        Files.writeString(wiki.context.file(Strategy.STRATEGY3, Purpose.TRAIN),
                "前" + sep + "かんじへんかんする\t漢字変換|する\n" + sep + "あめ\t雨\n", StandardCharsets.UTF_8);
        Files.writeString(wiki.context.file(Strategy.STRATEGY3, Purpose.VALID),
                sep + "かんじへんかん\t漢字変換\n", StandardCharsets.UTF_8);

        var counts = Strategy3.hintData(root);

        assertEquals(2, counts.get(0).rows());
        assertEquals(1, counts.get(0).hintedRows());
        assertEquals(1, counts.get(1).rows());
        List<String> train = Files.readAllLines(wiki.hint.file(Strategy.STRATEGY3, Purpose.TRAIN));
        // one wrong word may be added to a hinted row, chosen by the checksum of the row
        assertTrue(train.get(0).contains("かんじへんかん=漢字変換"), train.get(0));
        assertTrue(train.get(0).endsWith(sep + "前" + sep + "かんじへんかんする\t漢字変換|する"), train.get(0));
        assertEquals(sep + "あめ\t雨", train.get(1));
    }

    @Test
    void theHintedModelHasItsOwnNameAndTheCommandsAreListed() throws IOException, InterruptedException {
        assertEquals("strategy3-v4", Strategy3.H200_HINT_TRAINING_JOB.runName());
        assertEquals(List.of(0, 1, 2, 3), Strategy3.H200_HINT_TRAINING_JOB.gpuIds());
        assertTrue(Strategy3.H200_HINT_TRAINING_JOB.script().contains("--run-name strategy3-v4"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        StrategyMain.run(new String[] {"help"}, new PrintStream(bytes, true, StandardCharsets.UTF_8));
        String usage = bytes.toString(StandardCharsets.UTF_8);
        for (String command : List.of("strategy3-hint", "strategy3-v4-train-h200", "hint-strategy3-v4")) {
            assertTrue(usage.contains(command), command);
        }
    }

    @Test
    void evaluationUsesTheContextDataOfStep5AndTheCheckpointOfTheTrainingJob() {
        Strategy3 strategy3 = new Strategy3(Path.of("/tmp/s3root"), null);
        SplitContextDataAB files = strategy3.contextFiles();
        WikipediaDataLayout wiki = new WikipediaDataLayout(Path.of("/tmp/s3root"));
        assertEquals(wiki.context.file(Strategy.STRATEGY3, Purpose.TRAIN), files.training());
        assertEquals(wiki.context.file(Strategy.STRATEGY3, Purpose.VALID), files.trainingLoss());
        assertEquals(new Strategy2DataLayout(Path.of("/tmp/s3root")).contextTestA(), files.benchmarkTestA());
        assertTrue(Strategy3.TRAINING_JOB.bestCheckpoint().file().endsWith("checkpoints/strategy3-v2/best.pt"));
    }
}
