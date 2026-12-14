package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.github.oogasawa.slmime.dataprocessing.prod.PyRandom;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/** {@code build_dataset_g.cut_of}: the bunsetsu [start, end) to convert; the same choice for the same chunk and row. */
final class CutOf {

    private CutOf() {
    }

    static int[] cutOf(String chunkName, int index, String[] readings, String[] kanjis) {
        int count = kanjis.length;
        if (readings.length != count) {
            return new int[] {0, count};
        }
        CRC32 crc = new CRC32();
        crc.update(("cut:" + chunkName + ":" + index).getBytes(StandardCharsets.UTF_8));
        PyRandom rng = new PyRandom(crc.getValue());
        int start = (int) rng.randrange(count);
        int end = (int) rng.randint(start + 1, count);
        return new int[] {start, end};
    }
}
