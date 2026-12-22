package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import com.github.oogasawa.slmime.dataprocessing.prod.PyRandom;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/** {@code build_dataset_g.cut_of}: the bunsetsu [start, end) to convert; the same choice for the same chunk and row. */
final class CutOf {

    /** Not instantiable: static helper only. */
    private CutOf() {
    }

    /**
     * Chooses the part of the line to convert.
     *
     * @param chunkName the name of the chunk file
     * @param index     the row number in the chunk
     * @param readings  the readings of the bunsetsu
     * @param kanjis    the kanji forms of the bunsetsu
     * @return {start, end} of the bunsetsu to convert; the whole line if the two arrays differ in length
     */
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
