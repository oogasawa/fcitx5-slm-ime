package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests of the Zenzai comparison of step 10 of strategy 2: the commands equal those of the recipe of the earlier
 * experiment, and the input and the hypotheses are made as the plan says.
 */
class Strategy2ZenzaiTest {

    @Test
    void hiraganaBecomesKatakanaAndOtherCharactersStay() {
        assertEquals("キョウハ、ヨイテンキ。ABC漢字ー123ヴ", Strategy2.toKatakana("きょうは、よいてんき。ABC漢字ー123ゔ"));
        assertEquals("ァヶ", Strategy2.toKatakana("ぁゖ"));
        assertEquals("ゝゞ", Strategy2.toKatakana("ゝゞ"));
    }

    @Test
    void buildAndRunCommandsEqualTheRecipe() {
        assertEquals("swift build -c release --traits ZenzaiCPU -Xswiftc -strict-concurrency=minimal"
                + " -Xlinker -L./ -Xlinker -lggml -Xlinker -lggml-base -Xlinker -lggml-cpu -j 8",
                Strategy2.zenzaiSwiftBuildCommand());
        assertEquals("LD_LIBRARY_PATH=. .build/release/CliTool evaluate zz_in.json --zenz zenz-v3.2-small-Q5_K_M.gguf"
                + " --config_zenzai_inference_limit 10 --output zz_out.json",
                Strategy2.zenzaiEvaluateCommand("zz_in.json", "zz_out.json"));
        String build = Strategy2.zenzaiBuildScript("/work");
        assertTrue(build.contains("git checkout fddde10d346ed13b4ae0058327be38e8b26c8900"));
        assertTrue(build.contains("https://github.com/fkunn1326/llama.cpp/releases/download/b4846/"
                + "llama-b4846-bin-ubuntu-x64.zip"));
        assertTrue(build.contains("cp build/bin/lib*.so ."));
        assertTrue(build.contains("git submodule update --init --recursive"));
        assertTrue(Strategy2.zenzaiRunScript("/work").contains(
                Strategy2.zenzaiEvaluateCommand("in/$b", "out/$b")));
    }

    @Test
    void podManifestHasTheSettingsOfThePlan() {
        String manifest = ZenzaiPodRunner.podManifest();
        assertTrue(manifest.contains("name: zenzai-261221"));
        assertTrue(manifest.contains("image: swift:6.4.3-noble"));
        assertTrue(manifest.contains("requests: {cpu: \"4\", memory: 8Gi}"));
        assertTrue(manifest.contains("limits: {cpu: \"8\", memory: 16Gi}"));
    }

    @Test
    void scriptsWorkInTheGivenDirectory() {
        assertTrue(Strategy2.zenzaiBuildScript("/data/zz").contains("cd /data/zz\n"));
        assertTrue(Strategy2.zenzaiRunScript("/data/zz").startsWith("cd /data/zz/pkg\n"));
    }

    @Test
    void itemsHaveContextKatakanaReadingAndPlainTarget(@TempDir Path dir) throws IOException {
        Path selected = dir.resolve("selected.tsv");
        Files.writeString(selected, "前の文\u001fきょうは\t今日|は\n"
                + "\u001f \t \n"
                + "\u001fあめ\t雨\n", StandardCharsets.UTF_8);
        List<Strategy2.ZenzaiRow> rows = Strategy2.zenzaiRows(selected);
        assertEquals(2, rows.size());
        JsonNode items = new ObjectMapper().readTree(Strategy2.zenzaiItems(rows, 0, 100));
        assertEquals(2, items.size());
        assertEquals(0, items.get(0).get("index").asInt());
        assertEquals("前の文", items.get(0).get("left_context").asText());
        assertEquals("キョウハ", items.get(0).get("query").asText());
        assertEquals("今日は", items.get(0).get("answer").get(0).asText());
        assertEquals("", items.get(1).get("left_context").asText());
        assertEquals("アメ", items.get(1).get("query").asText());
    }

    @Test
    void outputIsTheFirstCandidateAndEmptyWhenThereIsNone() throws IOException {
        String input = "[{\"index\":7,\"query\":\"アメ\"},{\"index\":8,\"query\":\"ユキ\"}]";
        String result = "{\"items\":[{\"outputs\":[{\"text\":\"雨\",\"score\":1.0},{\"text\":\"飴\"}]},"
                + "{\"outputs\":[]}]}";
        JsonNode converted = new ObjectMapper().readTree(Strategy2.zenzaiConvertOutput(input, result));
        assertEquals(7, converted.get(0).get("index").asInt());
        assertEquals("雨", converted.get(0).get("output").asText());
        assertEquals(8, converted.get(1).get("index").asInt());
        assertEquals("", converted.get(1).get("output").asText());
    }

    @Test
    void inputsAreSplitIntoFilesOfOneHundredRows(@TempDir Path dir) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 250; i++) {
            sb.append("c\u001fあ").append(i).append('\t').append("亜\n");
        }
        Path selected = dir.resolve("selected.tsv");
        Files.writeString(selected, sb.toString(), StandardCharsets.UTF_8);
        assertEquals(250, Strategy2.zenzaiWriteInputs(selected, "test-A", dir.resolve("in")));
        ObjectMapper mapper = new ObjectMapper();
        assertEquals(100, mapper.readTree(Files.readString(dir.resolve("in/test-A-00000.json"))).size());
        JsonNode last = mapper.readTree(Files.readString(dir.resolve("in/test-A-00002.json")));
        assertEquals(50, last.size());
        assertEquals(200, last.get(0).get("index").asInt());
    }

    @Test
    void hypothesesHaveTheColumnsOfMozcAndCrashedRowsAreEmpty(@TempDir Path dir) throws IOException {
        List<Strategy2.ZenzaiRow> rows = List.of(
                new Strategy2.ZenzaiRow("", "あめ", "雨"),
                new Strategy2.ZenzaiRow("", "ゆき", "雪|だ"));
        Path out = dir.resolve("h.tsv");
        Strategy2.zenzaiWriteHypotheses(rows, Map.of(0, "雨"), out);
        List<String> lines = Files.readAllLines(out, StandardCharsets.UTF_8);
        assertEquals("kana\tref\thyp\tcer", lines.get(0));
        assertEquals("あめ\t雨\t雨\t0.000000", lines.get(1));
        assertEquals("ゆき\t雪だ\t\t1.000000", lines.get(2));
    }
}
