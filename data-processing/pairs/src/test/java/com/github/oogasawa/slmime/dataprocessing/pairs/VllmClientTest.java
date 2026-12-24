package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** Tests of {@link VllmClient}: reading the answer of the server, writing the request, and lining up the lines. */
class VllmClientTest {

    private static String body(String contentJson) {
        return "{\"id\":\"x\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":" + contentJson
                + ",\"refusal\":null},\"logprobs\":null,\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":1}}";
    }

    @Test
    void contentEndingInABackslashStopsAtItsClosingQuote() {
        // The JSON string "a\\" is the two characters a and backslash.
        assertEquals("a\\", VllmClient.extractContent(body("\"a\\\\\"")));
    }

    @Test
    void escapesOfJsonAreDecoded() {
        String json = "\"A\\u3042\\/B\\tC\\bD\\fE\\rF\\ud83d\\ude00G\"";
        assertEquals("Aあ/B\tC\bD\fE\rF😀G", VllmClient.extractContent(body(json)));
    }

    @Test
    void nullContentIsEmpty() {
        assertEquals("", VllmClient.extractContent(body("null")));
    }

    @Test
    void controlCharactersAreEscapedInTheRequest() {
        assertEquals("\"a\\u0001b\\u001f\\b\\f\"", VllmClient.jsonEscape("a\u0001b\u001f\b\f"));
    }

    @Test
    void theModelNameIsEscapedInTheRequest() throws IOException {
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, request -> "\"x\"");
        try {
            new VllmClient("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions", "m\"x")
                    .segment("今日は晴れ");
        } finally {
            server.stop(0);
        }
        assertEquals(1, requests.size());
        assertTrue(requests.get(0).contains("\"model\": \"m\\\"x\""), requests.get(0));
    }

    @Test
    void aLineTheModelDroppedDoesNotShiftTheLinesAfterIt() throws IOException {
        String l1 = "今日は|晴れ";
        String l2 = "明日は|雨";
        String l3 = "昨日は|曇り";
        List<String> requests = new CopyOnWriteArrayList<>();
        // The answer to a request is the pair of each of the three lines the request holds, but the answer to the
        // request that holds all three leaves out the second.
        HttpServer server = server(requests, request -> {
            List<String> present = List.of(l1, l2, l3).stream().filter(request::contains).toList();
            if (present.size() == 3) {
                present = List.of(l1, l3);
            }
            return "\"" + String.join("\\n", present.stream().map(l -> "あ|い\\t" + l).toList()) + "\"";
        });
        try {
            VllmClient client = new VllmClient("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions", "m");
            ActionResult result = client.toHiragana(l1 + "\n" + l2 + "\n" + l3);
            assertTrue(result.isSuccess());
            assertEquals(List.of("あ|い\t" + l1, "あ|い\t" + l2, "あ|い\t" + l3), result.getResult().lines().toList());
        } finally {
            server.stop(0);
        }
    }

    /** Answers the request that holds all the lines with {@code batchAnswer}, and a request of one line with its pair. */
    private static String answer(String request, List<String> all, List<String> batchAnswer) {
        List<String> present = all.stream().filter(request::contains).toList();
        if (present.size() == all.size()) {
            return "\"" + String.join("\\n", batchAnswer) + "\"";
        }
        return "\"" + String.join("\\n", present.stream().map(l -> "あ|い\\t" + l).toList()) + "\"";
    }

    @Test
    void aReplyWhoseRightColumnIsNotTheInputLineIsAskedAgain() throws IOException {
        String l1 = "今日は|晴れ";
        String l2 = "明日は|雨";
        List<String> all = List.of(l1, l2);
        List<String> requests = new CopyOnWriteArrayList<>();
        // The batch answer rewrites the second line (same number of boundaries, so only the text differs).
        HttpServer server = server(requests,
                request -> answer(request, all, List.of("あ|い\t" + l1, "あ|い\t別の|文")));
        try {
            VllmClient client = new VllmClient("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions", "m");
            ActionResult result = client.toHiragana(l1 + "\n" + l2);
            assertTrue(result.isSuccess());
            assertEquals(List.of("あ|い\t" + l1, "あ|い\t" + l2), result.getResult().lines().toList());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aReplyLineWithTwoTabsIsAskedAgain() throws IOException {
        String l1 = "今日は|晴れ";
        String l2 = "明日は|雨";
        List<String> all = List.of(l1, l2);
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests,
                request -> answer(request, all, List.of("あ|い\t" + l1, "あ|い\t" + l2 + "\t余分")));
        try {
            VllmClient client = new VllmClient("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions", "m");
            ActionResult result = client.toHiragana(l1 + "\n" + l2);
            assertTrue(result.isSuccess());
            assertEquals(List.of("あ|い\t" + l1, "あ|い\t" + l2), result.getResult().lines().toList());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anExtraReplyLineDoesNotBreakTheLinesThatMatch() throws IOException {
        String l1 = "今日は|晴れ";
        String l2 = "明日は|雨";
        List<String> all = List.of(l1, l2);
        List<String> requests = new CopyOnWriteArrayList<>();
        // The batch answer has a line of its own before the pairs, which shifts both of them.
        HttpServer server = server(requests,
                request -> answer(request, all, List.of("あ|い\t前置き|です", "あ|い\t" + l1, "あ|い\t" + l2)));
        try {
            VllmClient client = new VllmClient("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions", "m");
            ActionResult result = client.toHiragana(l1 + "\n" + l2);
            assertTrue(result.isSuccess());
            assertEquals(List.of("あ|い\t" + l1, "あ|い\t" + l2), result.getResult().lines().toList());
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer server(List<String> requests, java.util.function.Function<String, String> content)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(request);
            byte[] answer = body(content.apply(request)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        return server;
    }
}
