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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests of {@link ReadKanji} and {@link PieceReader} against a server that stands for the model. */
class ReadKanjiTest {

    @TempDir
    Path dir;

    /** The lines of text in a request, as {@link VllmClient} writes them after the prompt. */
    private static List<String> linesOf(String request) {
        String start = "入力テキスト:\\n";
        int from = request.indexOf(start) + start.length();
        return Arrays.asList(request.substring(from, request.indexOf('"', from)).split("\\\\n"));
    }

    /** The reading the server gives to a line: one あ for every bunsetsu. */
    private static String readingOf(String line) {
        return line.replaceAll("[^|]+", "あ");
    }

    /** Answers every line of a request with its reading and the line. */
    private static String goodAnswer(String request) {
        List<String> out = new ArrayList<>();
        for (String line : linesOf(request)) {
            out.add(readingOf(line) + "\\t" + line);
        }
        return "\"" + String.join("\\n", out) + "\"";
    }

    private Path benchmark(int rows) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("hiragana\tkanji\tpage\tsource");
        for (int i = 0; i < rows; i++) {
            lines.add("古い|よみ\t文" + i + "番|です\t" + i + "\twiki_0000001.tsv" + (i == 0 ? "\tskip" : ""));
        }
        Path file = dir.resolve("bench.tsv");
        Files.write(file, lines, StandardCharsets.UTF_8);
        return file;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    @Test
    void everyRowGetsTheReadingOfTheModelInTheOrderOfTheBenchmark() throws IOException {
        Path bench = benchmark(3);
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, ReadKanjiTest::goodAnswer);
        try {
            assertEquals(0, ReadKanji.run(new String[] {url(server), "m", "2", "2", "512", bench.toString(),
                    dir.resolve("out").toString()}));
        } finally {
            server.stop(0);
        }
        assertEquals(List.of("hiragana\tkanji\tpage\tsource",
                "あ|あ\t文0番|です\t0\twiki_0000001.tsv",
                "あ|あ\t文1番|です\t1\twiki_0000001.tsv",
                "あ|あ\t文2番|です\t2\twiki_0000001.tsv"),
                Files.readAllLines(dir.resolve("out/readings.tsv")));
        // Two rows in one request, with the max tokens given.
        assertEquals(2, requests.size());
        assertTrue(requests.stream().allMatch(r -> linesOf(r).size() <= 2 && r.contains("\"max_tokens\": 512")));
    }

    @Test
    void aReplyWhoseMarksMovedIsNotAReadingOfTheBenchmark() throws IOException {
        String line = "今日は|晴れ";
        Function<String, String> moved = request -> "\"きょう|はははれ\\t今日|は晴れ\"";
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, moved);
        try {
            // The client of the pairs takes it, because the text and the number of marks are the same ...
            assertEquals("きょう|はははれ\t今日|は晴れ", new VllmClient(url(server), "m").toHiragana(line).getResult());
            // ... but bunsetsu 1 of that reading is not bunsetsu 1 of the benchmark, so read-kanji leaves it empty.
            assertEquals("\t" + line, new VllmClient(url(server), "m", 10, 512, true).toHiragana(line).getResult());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aReplyWhoseReadingIsTheTextIsNotAReading() throws IOException {
        String line = "並立助詞を|意味する";
        // The answer to the batch writes the text in the place of the reading; the line asked alone gets a reading.
        Function<String, String> answer = request -> linesOf(request).size() > 1
                ? "\"" + line + "\\t" + line + "\\nあ|い\\t明日は|雨\""
                : "\"へいりつじょしを|いみする\\t" + line + "\"";
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, answer);
        try {
            String two = line + "\n明日は|雨";
            // The client of the pairs takes the text, because it has a hiragana ...
            assertEquals(line + "\t" + line,
                    new VllmClient(url(server), "m").toHiragana(two).getResult().lines().findFirst().get());
            // ... read-kanji asks the line again and gets its reading.
            assertEquals("へいりつじょしを|いみする\t" + line,
                    new VllmClient(url(server), "m", 10, 512, true).toHiragana(two).getResult().lines().findFirst()
                            .get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theAnswerToALineIsFoundByItsText() throws IOException {
        String line = "並立助詞を|意味する";
        // The batch is answered with the lines only written back; the line asked alone is answered with the format
        // first and the reading after it.
        Function<String, String> answer = request -> linesOf(request).size() > 1
                ? "\"" + line + "\\n明日は|雨\""
                : "\"ひらがな読み（文節を|で区切る）\\t漢字文（文節を|で区切る）\\n\\nへいりつじょしを|いみする\\t" + line
                        + "\"";
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, answer);
        try {
            assertEquals("へいりつじょしを|いみする\t" + line,
                    new VllmClient(url(server), "m", 10, 512, true).toHiragana(line + "\n明日は|雨").getResult()
                            .lines().findFirst().get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aLineAskedAloneMayBeAnsweredWithItsReadingOnly() throws IOException {
        String line = "並立助詞を|意味する";
        // Every request is answered with the reading only; it is taken only for a line asked alone.
        Function<String, String> answer = request -> linesOf(request).size() > 1
                ? "\"へいりつじょしを|いみする\\nあした|あめ\""
                : linesOf(request).get(0).equals(line) ? "\"へいりつじょしを|いみする\"" : "\"あしたは|あめ\"";
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, answer);
        try {
            VllmClient client = new VllmClient(url(server), "m", 1, 512, true);
            assertEquals("へいりつじょしを|いみする\t" + line, client.toHiragana(line).getResult().strip());
            // In a batch of two, the readings alone are not taken; each line is asked again alone.
            assertEquals(List.of("へいりつじょしを|いみする\t" + line, "あしたは|あめ\t明日は|雨"),
                    new VllmClient(url(server), "m", 10, 512, true).toHiragana(line + "\n明日は|雨").getResult()
                            .lines().toList());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aPieceThatIsThereIsNotReadAgain() throws IOException {
        Path bench = benchmark(3);
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, ReadKanjiTest::goodAnswer);
        try {
            String[] args = {url(server), "m", "1", "10", "512", bench.toString(), dir.resolve("out").toString()};
            assertEquals(0, ReadKanji.run(args));
            int first = requests.size();
            assertEquals(0, ReadKanji.run(args));
            assertEquals(first, requests.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void piecesReadsOnlyTheFirstPiecesAndDoesNotJoin() throws IOException {
        Path bench = benchmark(150);
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, ReadKanjiTest::goodAnswer);
        try {
            assertEquals(0, ReadKanji.run(new String[] {url(server), "m", "2", "10", "512", bench.toString(),
                    dir.resolve("out").toString(), "1"}));
            assertTrue(Files.exists(dir.resolve("out/parts/part_00000_pairs.tsv")));
            assertFalse(Files.exists(dir.resolve("out/parts/part_00001_pairs.tsv")));
            assertFalse(Files.exists(dir.resolve("out/readings.tsv")));
            assertEquals(101, Files.readAllLines(dir.resolve("out/parts/part_00000_pairs.tsv")).size());
            assertEquals(0, ReadKanji.run(new String[] {url(server), "m", "2", "10", "512", bench.toString(),
                    dir.resolve("out").toString()}));
            assertEquals(151, Files.readAllLines(dir.resolve("out/readings.tsv")).size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aServerThatFailsLeavesNoPieceAndExitsWithOne() throws IOException {
        Path bench = benchmark(3);
        List<String> requests = new CopyOnWriteArrayList<>();
        HttpServer server = server(requests, request -> null);
        try {
            assertEquals(1, ReadKanji.run(new String[] {url(server), "m", "1", "10", "512", bench.toString(),
                    dir.resolve("out").toString()}));
        } finally {
            server.stop(0);
        }
        try (var listing = Files.list(dir.resolve("out/parts"))) {
            assertEquals(0, listing.count());
        }
    }

    /** A server whose answer is {@code content} of the request, or status 500 when that is null. */
    private static HttpServer server(List<String> requests, Function<String, String> content) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(request);
            String c = content.apply(request);
            byte[] answer = (c == null ? "error" : "{\"choices\":[{\"message\":{\"content\":" + c + "}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(c == null ? 500 : 200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        return server;
    }
}
