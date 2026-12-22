package com.github.oogasawa.slmime.dataprocessing.prod.selectpages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The retries of the HTTP calls, against a local server that always answers with an error of the server. */
class HfDatasetSourceTest {

    @Test
    void doesNotWaitAfterTheLastFailedAttempt() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            List<Long> waits = new ArrayList<>();
            HfDatasetSource source = new HfDatasetSource("http://127.0.0.1:" + server.getAddress().getPort(),
                    "repo", "dir", waits::add);
            assertThrows(IOException.class, () -> source.commitOf("main"));
            // 5 attempts have 4 waits between them; a wait after the fifth would only delay the error
            assertEquals(List.of(2000L, 4000L, 8000L, 16000L), waits);
        } finally {
            server.stop(0);
        }
    }
}
