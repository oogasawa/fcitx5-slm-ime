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

    private static String row(int readingLength, int id) {
        return "ctx\u001f" + "あ".repeat(readingLength) + "\tt" + id + "\n";
    }

    @Test
    void choosesPerBandAndFallsBackToAllRowsOfASmallBand() {
        List<String> rows = new ArrayList<>();
        rows.add(row(5, 0));   // under 20: never chosen
        rows.add(row(20, 1));  // 20-29
        rows.add(row(29, 2));  // 20-29
        rows.add(row(30, 3));  // 30-39
        rows.add(row(65, 4));  // 60+
        rows.add(row(25, 5));  // 20-29
        // 2 per band: the band 20-29 has 3 rows and gives 2, the others give all their rows
        List<String> two = EngineRequestsOp.choosePerBand(rows, 2, -1, 1L);
        assertEquals(4, two.size());
        assertEquals(1, two.stream().filter(l -> l.endsWith("\tt3")).count());
        assertEquals(1, two.stream().filter(l -> l.endsWith("\tt4")).count());
        assertEquals(2, two.stream().filter(l -> l.endsWith("\tt1") || l.endsWith("\tt2") || l.endsWith("\tt5")).count());
        // the same seed gives the same rows; the order of the file is kept
        assertEquals(two, EngineRequestsOp.choosePerBand(rows, 2, -1, 1L));
        List<Integer> ids = two.stream().map(l -> Integer.parseInt(l.substring(l.lastIndexOf('t') + 1))).toList();
        assertEquals(ids.stream().sorted().toList(), ids);
        // a large N gives every row from 20 characters on
        assertEquals(5, EngineRequestsOp.choosePerBand(rows, 500, -1, 1L).size());
        // a source longer than the limit (the 65-character reading plus "ctx" and the separator) is left out
        assertEquals(4, EngineRequestsOp.choosePerBand(rows, 500, 60, 1L).size());
    }
}
