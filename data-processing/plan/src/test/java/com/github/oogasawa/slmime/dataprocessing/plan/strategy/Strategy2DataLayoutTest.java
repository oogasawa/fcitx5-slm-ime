package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Checks that {@link Strategy2DataLayout} gives each data of strategy 2 the place of its table.
 */
class Strategy2DataLayoutTest {

    private static final Path ROOT = Path.of("/r");

    private final Strategy2DataLayout layout = new Strategy2DataLayout(ROOT);

    @Test
    void pairIntermediateDirsAreThoseOfTheOrigins() {
        assertEquals(Path.of("/r/wikipedia/2-pair-intermediate"), layout.wikipediaPairIntermediateDir());
        assertEquals(Path.of("/r/fineweb2/2-pair-intermediate"), layout.fineweb2PairIntermediateDir());
    }

    @Test
    void bunsetsuChunkIsInTheTreeOfItsOrigin() {
        assertEquals(Path.of("/r/wikipedia/3-bunsetsu/strategy2-wiki_0000010_pairs.tsv"),
                layout.bunsetsuChunk(Path.of("/x/wiki_0000010.tsv")));
        assertEquals(Path.of("/r/fineweb2/3-bunsetsu/strategy2-fw_0000010_pairs.tsv"),
                layout.bunsetsuChunk(Path.of("/x/fw_0000010.tsv")));
    }

    @Test
    void dictFixedChunkAndChangesAreInTheTreeOfTheOrigin() {
        Path wiki = Path.of("/r/wikipedia/3-bunsetsu/strategy2-wiki_0000010_pairs.tsv");
        Path fw = Path.of("/r/fineweb2/3-bunsetsu/strategy2-fw_0000010_pairs.tsv");
        assertEquals(Path.of("/r/wikipedia/4-dict-fixed-bunsetsu/strategy2-wiki_0000010_pairs.tsv"),
                layout.dictFixedBunsetsuChunk(wiki));
        assertEquals(Path.of("/r/fineweb2/4-dict-fixed-bunsetsu/strategy2-fw_0000010_pairs.tsv"),
                layout.dictFixedBunsetsuChunk(fw));
        assertEquals(Path.of("/r/wikipedia/4-dict-fixed-bunsetsu/strategy2-changes.tsv"), layout.changes(wiki));
        assertEquals(Path.of("/r/fineweb2/4-dict-fixed-bunsetsu/strategy2-changes.tsv"), layout.changes(fw));
    }

    @Test
    void dataOfBothOriginsIsInTheTreeOfStrategy2() {
        assertEquals(Path.of("/r/strategy2/4-dict-fixed-bunsetsu/strategy2-train.tsv"),
                layout.dictFixedBunsetsu(Purpose.TRAIN));
        assertEquals(Path.of("/r/strategy2/4-dict-fixed-bunsetsu/strategy2-valid.tsv"),
                layout.dictFixedBunsetsu(Purpose.VALID));
        assertEquals(Path.of("/r/strategy2/5-context/strategy2-train.tsv"), layout.context(Purpose.TRAIN));
        assertEquals(Path.of("/r/strategy2/5-context/strategy2-valid.tsv"), layout.context(Purpose.VALID));
        assertEquals(Path.of("/r/strategy2/6-hint/strategy2-train.tsv"), layout.hint(Purpose.TRAIN));
        assertEquals(Path.of("/r/strategy2/6-hint/strategy2-valid.tsv"), layout.hint(Purpose.VALID));
        assertEquals(Path.of("/r/strategy2/6-hint/strategy2-test-A.tsv"), layout.hintTestA());
        assertEquals(Path.of("/r/strategy2/6-hint/strategy2-test-B.tsv"), layout.hintTestB());
        assertEquals(Path.of("/r/dictionaries/hard_words2b_jmed.tsv"), layout.hardWords());
        assertEquals(Path.of("/r/dictionaries/common_words3.tsv"), layout.commonWords());
    }

    @Test
    void dataOfBothOriginsHasNoBenchmarkTestData() {
        assertThrows(IllegalArgumentException.class, () -> layout.context(Purpose.EVAL));
        assertThrows(IllegalArgumentException.class, () -> layout.dictFixedBunsetsu(Purpose.ALL));
    }

    @Test
    void testAIsOfWikipediaAndTestBOfFineweb2() {
        assertEquals(Path.of("/r/wikipedia/4-dict-fixed-bunsetsu/strategy1-eval.tsv"), layout.dictFixedBunsetsuTestA());
        assertEquals(Path.of("/r/wikipedia/5-context/strategy1-eval.tsv"), layout.contextTestA());
        assertEquals(Path.of("/r/fineweb2/4-dict-fixed-bunsetsu/strategy2-eval.tsv"), layout.dictFixedBunsetsuTestB());
        assertEquals(Path.of("/r/fineweb2/5-context/strategy2-eval.tsv"), layout.contextTestB());
    }

    @Test
    void chunkNameLeavesOutTheStrategy() {
        assertEquals("fw_0000010_pairs.tsv",
                Strategy2DataLayout.chunkName(Path.of("/r/fineweb2/4-dict-fixed-bunsetsu/strategy2-fw_0000010_pairs.tsv")));
        assertThrows(IllegalArgumentException.class,
                () -> Strategy2DataLayout.chunkName(Path.of("strategy1-wiki_0000010_pairs.tsv")));
    }

    @Test
    void dictFixedChunksOfBothOriginsInNameOrder(@TempDir Path root) throws IOException {
        Strategy2DataLayout temp = new Strategy2DataLayout(root);
        Path wiki = Files.createDirectories(root.resolve("wikipedia/4-dict-fixed-bunsetsu"));
        Path fw = Files.createDirectories(root.resolve("fineweb2/4-dict-fixed-bunsetsu"));
        for (String name : List.of("strategy2-wiki_0000001_pairs.tsv", "strategy2-wiki_0000000_pairs.tsv",
                "strategy2-changes.tsv", "strategy1-eval.tsv")) {
            Files.createFile(wiki.resolve(name));
        }
        for (String name : List.of("strategy2-fw_0000002_pairs.tsv", "strategy2-eval.tsv")) {
            Files.createFile(fw.resolve(name));
        }
        assertEquals(List.of(fw.resolve("strategy2-fw_0000002_pairs.tsv"), wiki.resolve("strategy2-wiki_0000000_pairs.tsv"),
                wiki.resolve("strategy2-wiki_0000001_pairs.tsv")), temp.dictFixedBunsetsuChunks());
    }

    @Test
    void purposeIsDecidedByTheChunkNameWithoutTheStrategy() {
        // The CRC32 of "wiki_0000087_pairs.tsv" is 0 modulo 100; that of "strategy2-wiki_0000087_pairs.tsv" is 69.
        assertEquals(Purpose.VALID, Strategy2.purposeOf(Path.of("strategy2-wiki_0000087_pairs.tsv"), Set.of()));
        assertEquals(Purpose.TRAIN, Strategy2.purposeOf(Path.of("strategy2-wiki_0000000_pairs.tsv"), Set.of()));
        assertEquals(Purpose.EVAL,
                Strategy2.purposeOf(Path.of("strategy2-wiki_0000087_pairs.tsv"), Set.of("wiki_0000087.tsv")));
    }
}
