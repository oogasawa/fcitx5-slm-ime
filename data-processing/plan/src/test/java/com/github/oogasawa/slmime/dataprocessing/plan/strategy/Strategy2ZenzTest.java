package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests of the measurement of zenz v3.2-small alone (section G of the plan of step 10 of strategy 2): the prompt is
 * the v3 form of {@code bench_zenz.py}, the server arguments are those of the plan, and the runner treats the
 * answers and the rows that do not fit as the plan says (with a stand-in for {@code llama-server}).
 */
class Strategy2ZenzTest {

    private static final String CONTEXT = "";
    private static final String INPUT = "";
    private static final String OUTPUT = "";

    @Test
    void promptEqualsTheV3FormOfBenchZenz() {
        // bench_zenz.py: (("" + ctx) if ctx else "") + "" + inp + "", with ctx = context_text[-40:]
        assertEquals(CONTEXT + "前の文" + INPUT + "キョウハ" + OUTPUT, Strategy2.zenzPrompt("前の文", "キョウハ"));
        assertEquals(INPUT + "キョウハ" + OUTPUT, Strategy2.zenzPrompt("", "キョウハ"));
        String longContext = "あ".repeat(10) + "い".repeat(40);
        assertEquals(CONTEXT + "い".repeat(40) + INPUT + "ア" + OUTPUT, Strategy2.zenzPrompt(longContext, "ア"));
        // a character outside the BMP counts as one character, as in the Python string
        String supplementary = "𠮷".repeat(41);
        assertEquals(CONTEXT + "𠮷".repeat(40) + INPUT + "ア" + OUTPUT,
                Strategy2.zenzPrompt(supplementary, "ア"));
    }

    @Test
    void limitAndServerArgumentsAreThoseOfThePlan() {
        assertEquals(4 + 32, Strategy2.zenzMaxTokens("キョウハ"));
        assertEquals(List.of("-m", "m.gguf", "--port", "18601", "--host", "127.0.0.1", "-t", "4", "--override-kv",
                "tokenizer.ggml.pre=str:gpt-2", "-c", "1024", "-ngl", "0", "--parallel", "1", "--no-webui",
                "--no-warmup"), Strategy2.zenzServerArguments("m.gguf", 18601));
        assertEquals(List.of("strategy2-v2", "zenzai", "zenz", "strategy1-v2", "mozc", "anthy"),
                Strategy2.ZENZ_TABLE_SYSTEMS);
    }

    /** A stand-in for llama-server: the tokens are the code points of the prompt; the answer is fixed. */
    private static HttpServer standIn(List<String> completions) throws IOException {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ObjectMapper mapper = new ObjectMapper();
        http.createContext("/tokenize", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertTrue(request.path("parse_special").asBoolean());
            assertFalse(request.path("add_special").asBoolean());
            var tokens = mapper.createArrayNode();
            request.path("content").asText().codePoints().forEach(tokens::add);
            byte[] body = mapper.writeValueAsBytes(mapper.createObjectNode().set("tokens", tokens));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.createContext("/completion", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            completions.add(request.path("n_predict").asInt() + ":" + request.path("temperature").asInt() + ":"
                    + request.path("top_k").asInt() + ":" + request.path("prompt").size());
            byte[] body = mapper.writeValueAsBytes(mapper.createObjectNode().put("content", "今日|は"));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        http.start();
        return http;
    }

    @Test
    void runnerAsksGreedilyWithTheLimitAndSkipsRowsThatDoNotFit(@TempDir Path root) throws IOException {
        Path strategy2 = root.resolve("evaluation").resolve("strategy2");
        Files.createDirectories(strategy2);
        String longReading = "あ".repeat(1000);
        for (String benchmark : List.of("test-A", "test-B")) {
            Files.writeString(strategy2.resolve("strategy2-v2__" + benchmark + ".full.selected.tsv"),
                    "前\u001fきょうは\t今日|は\n"
                    + "\u001f" + longReading + "\t長い\n"
                    + "\u001fあめ\t雨\n", StandardCharsets.UTF_8);
        }
        List<String> completions = new ArrayList<>();
        HttpServer http = standIn(completions);
        try (ZenzAloneRunner.Server server = ZenzAloneRunner.Server.attach(http.getAddress().getPort())) {
            ZenzAloneRunner.run(server, root, 0, 2, new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
            ZenzAloneRunner.run(server, root, 1, 2, new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
            // running a part again converts nothing
            int before = completions.size();
            ZenzAloneRunner.run(server, root, 0, 2, new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
            assertEquals(before, completions.size());
        } finally {
            http.stop(0);
        }
        // 2 benchmarks x 2 rows that fit; the prompt of "前" + "キョウハ" has 1+1+1+4+1 tokens, the limit is 4 + 32
        assertEquals(4, completions.size());
        assertTrue(completions.contains("36:0:1:8"));
        Path out = root.resolve("evaluation").resolve("zenz").resolve("out");
        List<Integer> skipped = new ArrayList<>();
        Map<Integer, String> outputs = Strategy2.zenzOutputs(out, "test-A", skipped);
        assertEquals(List.of(1), skipped);
        assertEquals(Map.of(0, "今日は", 2, "今日は"), outputs);
    }

    @Test
    void checkReportsItemsThatDifferFromTheEarlierOutput(@TempDir Path dir) throws IOException {
        StringBuilder items = new StringBuilder("[");
        StringBuilder earlier = new StringBuilder("[");
        for (int i = 0; i < ZenzAloneRunner.CHECK_ITEMS; i++) {
            String sep = i == 0 ? "" : ",";
            items.append(sep).append("{\"index\":").append(i).append(",\"context_text\":\"\",\"input\":\"キョウ\"}");
            // the stand-in answers 今日は with a prompt of 1 + 3 + 1 tokens; item 7 differs
            earlier.append(sep).append("{\"index\":").append(i).append(",\"output\":\"")
                    .append(i == 7 ? "京は" : "今日は").append("\",\"ntok_prompt\":5}");
        }
        Files.writeString(dir.resolve("items.json"), items.append("]"), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("previous.json"), earlier.append("]"), StandardCharsets.UTF_8);
        HttpServer http = standIn(new ArrayList<>());
        try (ZenzAloneRunner.Server server = ZenzAloneRunner.Server.attach(http.getAddress().getPort())) {
            assertEquals(List.of(7), ZenzAloneRunner.check(server, dir.resolve("items.json"),
                    dir.resolve("previous.json")));
        } finally {
            http.stop(0);
        }
    }

    @Test
    void checkOfAFileWithFewerItemsThanTheCheckSizeComparesWhatIsThere(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("items.json"),
                "[{\"index\":0,\"context_text\":\"\",\"input\":\"キョウ\"},"
                + "{\"index\":1,\"context_text\":\"\",\"input\":\"キョウ\"},"
                + "{\"index\":2,\"context_text\":\"\",\"input\":\"キョウ\"}]", StandardCharsets.UTF_8);
        // the earlier output has two items only: the third one has nothing to equal
        Files.writeString(dir.resolve("previous.json"),
                "[{\"index\":0,\"output\":\"今日は\",\"ntok_prompt\":5},"
                + "{\"index\":1,\"output\":\"今日は\",\"ntok_prompt\":5}]", StandardCharsets.UTF_8);
        HttpServer http = standIn(new ArrayList<>());
        try (ZenzAloneRunner.Server server = ZenzAloneRunner.Server.attach(http.getAddress().getPort())) {
            assertEquals(List.of(2), ZenzAloneRunner.check(server, dir.resolve("items.json"),
                    dir.resolve("previous.json")));
        } finally {
            http.stop(0);
        }
    }
}
