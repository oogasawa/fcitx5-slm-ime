package com.github.oogasawa.slmime.dataprocessing.pairs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of the exit code of {@link MakePairs}. */
class MakePairsExitCodeTest {

    @TempDir
    Path dir;

    /** A server that answers every request with an error, as a server does that is out of order. */
    private static HttpServer failingServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    @Test
    void aFailedChunkMakesTheExitCodeOne() throws IOException {
        Path chunk = dir.resolve("chunk.tsv");
        Files.writeString(chunk, "hiragana\tkanji\tpage\n\t今日は晴れ\t1\n");
        Path order = dir.resolve("order.txt");
        Files.writeString(order, chunk + "\n");
        HttpServer server = failingServer();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions=m=1";
            assertEquals(1, MakePairs.run(new String[] {endpoint, order.toString(), dir.resolve("out").toString()}));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void noChunkToMakeMakesTheExitCodeZero() throws IOException {
        Path order = dir.resolve("order.txt");
        Files.writeString(order, "");
        assertEquals(0, MakePairs.run(new String[] {"http://127.0.0.1:1/v1/chat/completions=m=1", order.toString(),
                dir.resolve("out").toString()}));
    }
}
