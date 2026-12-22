package com.github.oogasawa.slmime.dataprocessing.plan.data;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A file name given without a directory has no parent path; the downloads must still work with it. */
class PathWithoutParentTest {

    @Test
    void readingDictionaryCheckAcceptsABareFileName() throws IOException {
        Path bare = Path.of("no-such-dictionary-" + System.nanoTime());
        assertTrue(ReadingDictionaries.missing(bare));
    }

    @Test
    void dumpDownloadToABareFileNameFailsOnTheServerAnswerNotOnTheName() throws Exception {
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        http.start();
        Path bare = Path.of("no-such-dump-" + System.nanoTime() + ".bz2");
        try {
            IOException e = assertThrows(IOException.class, () -> WikipediaDump.download(bare,
                    "http://127.0.0.1:" + http.getAddress().getPort() + "/dump.bz2"));
            assertTrue(e.getMessage().contains("answered 404"), e.getMessage());
        } finally {
            http.stop(0);
            Files.deleteIfExists(bare);
        }
        assertEquals(false, Files.exists(bare));
    }
}
