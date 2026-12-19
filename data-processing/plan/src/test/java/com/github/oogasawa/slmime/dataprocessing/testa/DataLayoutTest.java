package com.github.oogasawa.slmime.dataprocessing.testa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Strategy;
import com.github.oogasawa.slmime.dataprocessing.testa.DataLayout.Form;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class DataLayoutTest {

    private final DataLayout wikipedia = new WikipediaDataLayout(Path.of("/w"));

    private final DataLayout fineweb2 = DataLayout.of(Origin.FINEWEB2, Path.of("/w"));

    @Test
    void theFormNamesTheDirectoryAndTheStrategyAndPurposeNameTheFile() {
        assertEquals(Path.of("/w/wikipedia/3-bunsetsu"), wikipedia.dir(Form.BUNSETSU));
        assertEquals(Path.of("/w/wikipedia/3-bunsetsu/strategy1-eval.tsv"),
                wikipedia.file(Strategy.STRATEGY1, Form.BUNSETSU, Purpose.EVAL));
        assertEquals(Path.of("/w/fineweb2/6-hint/strategy2-all.tsv"),
                fineweb2.file(Strategy.STRATEGY2, Form.HINT, Purpose.ALL));
        assertThrows(IllegalArgumentException.class,
                () -> wikipedia.file(Strategy.STRATEGY1, Form.ORIGINAL, Purpose.ALL));
    }

    @Test
    void eachOriginHasItsOriginalFileAndChunkNames() {
        assertEquals(Path.of("/w/wikipedia/1-original/all.xml.bz2"), wikipedia.original());
        assertEquals(Path.of("/w/fineweb2/1-original/all.parquet"), fineweb2.original());
        assertEquals("wiki_0000010.tsv", wikipedia.chunkName(10));
        assertEquals("fw_0000010.tsv", fineweb2.chunkName(10));
    }

    @Test
    void theBunsetsuDataOfAChunkHasTheStrategyInItsName() {
        assertEquals("strategy1-wiki_0000010_pairs.tsv",
                wikipedia.pairsName(Strategy.STRATEGY1, Path.of("x/wiki_0000010.tsv")));
        assertEquals(Path.of("/w/wikipedia/4-dict-fixed-bunsetsu/strategy3-changes.tsv"),
                wikipedia.changes(Strategy.STRATEGY3));
    }

    @Test
    void theFormsAreNumberedInTheirOrder() {
        for (Form form : Form.values()) {
            assertTrue(form.dirName.startsWith((form.ordinal() + 1) + "-"), form.dirName);
        }
    }
}
