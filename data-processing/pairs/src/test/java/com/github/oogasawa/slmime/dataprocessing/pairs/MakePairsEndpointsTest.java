package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link MakePairs} with several servers, which are fake servers on the local host. */
class MakePairsEndpointsTest {

    @TempDir
    Path dir;

    private static HttpServer fakeServer(AtomicInteger requests) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.incrementAndGet();
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String content = request.contains("OCRテキスト") ? "今日は|晴れ" : "きょうは|はれ\\t今日は|晴れ";
            byte[] body = ("{\"choices\":[{\"message\":{\"content\":\"" + content + "\"}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private List<Path> chunks(int n) throws IOException {
        List<Path> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Path chunk = dir.resolve(String.format("wiki_%07d.tsv", i));
            Files.writeString(chunk, "hiragana\tkanji\tpage\n\t今日は晴れ\t1\n");
            list.add(chunk);
        }
        return list;
    }

    private static String urlOf(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    @Test
    void parseReadsUrlModelWorkers() {
        MakePairs.Endpoint endpoint = MakePairs.Endpoint.parse("http://h:8001/v1/chat/completions=gemma4-31b=32");
        assertEquals("http://h:8001/v1/chat/completions", endpoint.url());
        assertEquals("gemma4-31b", endpoint.model());
        assertEquals(32, endpoint.workers());
        assertThrows(IllegalArgumentException.class, () -> MakePairs.Endpoint.parse("http://h:8001"));
        assertThrows(IllegalArgumentException.class, () -> MakePairs.Endpoint.parse("u=m=0"));
    }

    @Test
    void twoServersShareTheChunks() throws IOException {
        AtomicInteger a = new AtomicInteger();
        AtomicInteger b = new AtomicInteger();
        HttpServer serverA = fakeServer(a);
        HttpServer serverB = fakeServer(b);
        try {
            Path out = dir.resolve("out");
            Files.createDirectories(out);
            int made = MakePairs.make(List.of(new MakePairs.Endpoint(urlOf(serverA), "m", 2),
                    new MakePairs.Endpoint(urlOf(serverB), "m", 2)), chunks(8), chunk -> MakePairs.pairsOf(chunk, out));
            assertEquals(8, made);
            try (var files = Files.list(out)) {
                assertEquals(8, files.filter(p -> p.getFileName().toString().endsWith("_pairs.tsv")).count());
            }
            assertTrue(a.get() > 0 && b.get() > 0, "both servers got requests: " + a + " " + b);
        } finally {
            serverA.stop(0);
            serverB.stop(0);
        }
    }

    @Test
    void deadServerDoesNotStopTheOthers() throws IOException {
        AtomicInteger live = new AtomicInteger();
        HttpServer server = fakeServer(live);
        try {
            Path out = dir.resolve("out");
            Files.createDirectories(out);
            List<Path> chunks = chunks(12);
            // Port 1 on the local host refuses connections.
            int made = MakePairs.make(List.of(new MakePairs.Endpoint(urlOf(server), "m", 1),
                    new MakePairs.Endpoint("http://127.0.0.1:1/v1/chat/completions", "m", 1)), chunks,
                    chunk -> MakePairs.pairsOf(chunk, out));
            // The dead maker loses at most three chunks before it gives up; the next run makes them.
            assertTrue(made >= 9, "made " + made);
            int again = MakePairs.make(List.of(new MakePairs.Endpoint(urlOf(server), "m", 1)), chunks,
                    chunk -> MakePairs.pairsOf(chunk, out));
            assertEquals(12 - made, again);
        } finally {
            server.stop(0);
        }
    }
}
