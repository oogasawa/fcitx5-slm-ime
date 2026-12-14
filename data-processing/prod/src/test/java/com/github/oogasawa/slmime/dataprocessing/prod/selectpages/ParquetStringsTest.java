package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * Reads three small Parquet files that pyarrow wrote (dictionary pages with ZSTD, plain pages of data page version 2
 * with ZSTD, dictionary pages with GZIP; some nulls) and compares a digest of every column of every row group with
 * the one that pyarrow gives.
 */
class ParquetStringsTest {

    @Test
    void everyRowGroupAndColumnIsReadAsPyarrowReadsIt() throws Exception {
        int checked = 0;
        String openName = null;
        ParquetStrings pf = null;
        RangeSource src = null;
        try {
            for (String line : Files.readAllLines(TestFiles.resource("parquet_digests.tsv"))) {
                String[] f = line.split("\t");
                if (!f[0].equals(openName)) {
                    if (src != null) {
                        src.close();
                    }
                    openName = f[0];
                    src = new FileRangeSource(TestFiles.resource("parquet/" + openName));
                    pf = new ParquetStrings(src);
                }
                String[] values = pf.readColumn(Integer.parseInt(f[1]), f[2]);
                assertEquals(Integer.parseInt(f[3]), values.length);
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                for (String v : values) {
                    md.update(v == null ? new byte[] {1} : PyText.encodeUtf8(v));
                    md.update((byte) 0);
                }
                assertEquals(f[4], HexFormat.of().formatHex(md.digest()), line);
                checked++;
            }
        } finally {
            if (src != null) {
                src.close();
            }
        }
        assertEquals(200, checked);
    }

    @Test
    void rowGroupCountsAreThoseOfTheFiles() throws IOException {
        try (RangeSource s = new FileRangeSource(TestFiles.resource("parquet/000_00001.parquet"))) {
            assertEquals(30, new ParquetStrings(s).numRowGroups());
        }
    }
}
