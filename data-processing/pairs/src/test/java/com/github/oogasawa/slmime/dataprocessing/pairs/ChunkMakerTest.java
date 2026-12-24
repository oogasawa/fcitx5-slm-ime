package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link ChunkMaker}. */
class ChunkMakerTest {

    /** A writer whose disk fills up: it writes the first page, and every later write fails as on /dev/full. */
    private static final class FullDiskWriter extends PairWriter {

        private int writes = 0;

        @Override
        public ActionResult writePairs(String response) {
            writes++;
            if (writes > 1) {
                return new ActionResult(false, "Flush failed: No space left on device");
            }
            return super.writePairs(response);
        }
    }

    @TempDir
    Path dir;

    private static String body(String content) {
        return "{\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"" + content
                + "\"},\"finish_reason\":\"stop\"}]}";
    }

    /** A server that segments a page as one line, and reads that line. */
    private static HttpServer server() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String content = request.contains("OCRテキスト") ? "今日は|晴れ" : "あ|い\\t今日は|晴れ";
            byte[] answer = body(content).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void aChunkWhosePairsCouldNotBeWrittenToTheEndIsNotSaved() throws IOException {
        Path chunk = dir.resolve("chunk.tsv");
        Files.writeString(chunk, "hiragana\tkanji\tpage\n\t今日は晴れ\t1\n\t今日は晴れ\t2\n\t今日は晴れ\t3\n");
        Path out = dir.resolve("chunk_pairs.tsv");
        HttpServer server = server();
        try {
            ChunkMaker maker = new ChunkMaker("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions", "m", c -> out, "w1") {
                @Override
                PairWriter newWriter() {
                    return new FullDiskWriter();
                }
            };
            assertFalse(maker.make(chunk));
        } finally {
            server.stop(0);
        }
        assertFalse(Files.exists(out), "a half-written chunk must not be the finished product");
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            assertEquals(1, files.count(), "no temporary file is left");
        }
    }

    @Test
    void aChunkWhoseEveryPageIsWrittenIsSaved() throws IOException {
        Path chunk = dir.resolve("chunk.tsv");
        Files.writeString(chunk, "hiragana\tkanji\tpage\n\t今日は晴れ\t1\n");
        Path out = dir.resolve("chunk_pairs.tsv");
        Function<Path, Path> pairsOf = c -> out;
        HttpServer server = server();
        try {
            assertTrue(new ChunkMaker("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v1/chat/completions", "m", pairsOf, "w1").make(chunk));
        } finally {
            server.stop(0);
        }
        assertTrue(Files.exists(out));
    }
}
