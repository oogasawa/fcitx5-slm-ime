package com.github.oogasawa.slmime.dataprocessing.corpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link JmdictPairs}, with a fake server on the local host. */
class JmdictPairsTest {

    @TempDir
    Path dir;

    @Test
    void aDownloadThatCannotBeReadLeavesNoPartialFile() throws Exception {
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        try (GZIPOutputStream out = new GZIPOutputStream(gz)) {
            out.write("<entry>\n<keb>日本語</keb>\n<reb>にほんご</reb>\n</entry>\n".getBytes(StandardCharsets.UTF_8));
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/good", exchange -> send(exchange, gz.toByteArray()));
        server.createContext("/bad", exchange -> send(exchange, "not gzip".getBytes(StandardCharsets.UTF_8)));
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Path out = dir.resolve("pairs.tsv");
        try {
            assertThrows(IOException.class, () -> JmdictPairs.download(out, base + "/good", base + "/bad"));
        } finally {
            server.stop(0);
        }
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(0, files.filter(f -> f.getFileName().toString().endsWith(".partial")).count());
        }
    }

    @Test
    void aFailedWriteLeavesNoFileAtTheOutputName() throws Exception {
        Path gz = dir.resolve("dict.gz");
        try (GZIPOutputStream out = new GZIPOutputStream(Files.newOutputStream(gz))) {
            out.write("<entry>\n<keb>日本語</keb>\n<reb>にほんご</reb>\n</entry>\n".getBytes(StandardCharsets.UTF_8));
        }
        Path out = dir.resolve("pairs.tsv");
        // The file written first is named OUT.partial; here that name leads to /dev/full, which refuses every byte.
        Files.createSymbolicLink(dir.resolve("pairs.tsv.partial"), Path.of("/dev/full"));
        assertThrows(IOException.class, () -> JmdictPairs.write(java.util.List.of(gz), out));
        assertEquals(false, Files.exists(out), "the output is not there when its writing failed");
    }

    private static void send(com.sun.net.httpserver.HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
