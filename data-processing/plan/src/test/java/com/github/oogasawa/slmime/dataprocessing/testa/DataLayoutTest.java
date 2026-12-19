package com.github.oogasawa.slmime.dataprocessing.testa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.oogasawa.slmime.dataprocessing.plan.type.Origin;
import com.github.oogasawa.slmime.dataprocessing.plan.type.Purpose;
import com.github.oogasawa.slmime.dataprocessing.testa.DataLayout.Form;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class DataLayoutTest {

    private final DataLayout layout = new DataLayout(Path.of("/w"));

    @Test
    void eachDataSetHasTheDirectoryOfItsAxes() {
        assertEquals(Path.of("/w/wikipedia/2-pair-intermediate"), layout.dir(Origin.WIKIPEDIA, Form.PAIR_INTERMEDIATE));
        assertEquals(Path.of("/w/wikipedia/eval/3-bunsetsu"), layout.dir(Origin.WIKIPEDIA, Purpose.EVAL, Form.BUNSETSU));
        assertEquals(Path.of("/w/fineweb2/train/6-hint"), layout.dir(Origin.FINEWEB2, Purpose.TRAIN, Form.HINT));
        assertEquals(Path.of("/w/benchmark/wikipedia-5M_test-A.tsv"), layout.testA());
        assertEquals(Path.of("/w/benchmark/wikipedia-5M_test-B.tsv"), layout.testB());
    }

    @Test
    void theFormsAreNumberedInTheirOrder() {
        for (Form form : Form.values()) {
            assertTrue(form.dirName.startsWith((form.ordinal() + 1) + "-"), form.dirName);
        }
    }
}
