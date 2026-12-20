package com.github.oogasawa.slmime.dataprocessing.prod;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The choice of rows and the requests, against values computed by hand. */
class EngineRequestsOpTest {

    @TempDir Path dir;

    private static List<String> lines(int n) {
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            lines.add("c\u001fr" + i + "\tt" + i + "\n");
        }
        return lines;
    }

    @Test
    void choosesEveryStepthRowLikeGreedyCheck() {
        // 10 rows, count 3: step 3, so rows 0, 3 and 6
        assertEquals(List.of("c\u001fr0\tt0", "c\u001fr3\tt3", "c\u001fr6\tt6"), EngineRequestsOp.choose(lines(10), 3, -1));
        // count above the rows: step 1, all rows
        assertEquals(10, EngineRequestsOp.choose(lines(10), 300, -1).size());
        // count 0: all rows
        assertEquals(10, EngineRequestsOp.choose(lines(10), 0, -1).size());
    }

    @Test
    void leavesOutRowsWithALongSource() {
        // the sources "c\u001fr0" .. "c\u001fr9" have 4 code points; "c\u001fr10" has 5
        List<String> rows = new ArrayList<>(lines(3));
        rows.add("c\u001fr10\tt10\n");
        assertEquals(3, EngineRequestsOp.choose(rows, 0, 4).size());
    }

    @Test
    void writesOneRequestPerChosenRow() throws Exception {
        Path source = dir.resolve("source.tsv");
        Path requests = dir.resolve("requests.jsonl");
        Path selected = dir.resolve("selected.tsv");
        Path plain = dir.resolve("plain.tsv");
        Files.writeString(source, "前の文\u001fきょうは\t今日|は\n", StandardCharsets.UTF_8);
        new EngineRequestsOp().run(new String[] {source.toString(), requests.toString(), selected.toString(),
            "--count", "0", "--plain-out", plain.toString()});
        assertEquals("{\"path\":\"/api/segment-convert\",\"request\":{\"input\":\"きょうは\",\"context\":\"前の文\",\"n\":1}}\n",
                Files.readString(requests));
        assertEquals("前の文\u001fきょうは\t今日|は\n", Files.readString(selected));
        assertEquals("きょうは\t今日は\n", Files.readString(plain));
    }
}
