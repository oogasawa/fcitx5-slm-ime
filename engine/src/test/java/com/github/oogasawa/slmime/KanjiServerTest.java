package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.scivicslab.pojoactor.core.ActorRef;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class KanjiServerTest {

    /** A model, one request at a time as the actor of the server takes them; the first one waits for the test. */
    private static final class BusyModel {
        final List<String> order = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        String translate(String kana) {
            order.add(kana);
            firstStarted.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return kana;
        }
    }

    /**
     * While the model is busy, three live conversions and then a key's request come: the key's request is answered
     * first, and of the live conversions only the newest is computed.
     */
    @Test
    void aKeysRequestGoesBeforeTheLiveConversionsAndOnlyTheNewestOfThemIsComputed() throws Exception {
        ActorRef<BusyModel> model = new ActorRef<>("model", new BusyModel());
        ActorRef<ModelTurns> turns = new ActorRef<>("turns", new ModelTurns());
        BusyModel busy = Actors.ask(model, m -> m);
        ImeApi ime = new ImeApi((kana, context) -> Actors.ask(model, m -> m.translate(kana)),
                (reading, limit) -> List.of());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        int port = server.getAddress().getPort();
        server.setExecutor(threads);
        KanjiServer.addModelContexts(server, ime, new ModelGate(turns), new AccessGuard("t", port));
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            List<CompletableFuture<String>> answers = new ArrayList<>();
            String[] bodies = {
                "{\"input\":\"あ\"}",
                "{\"input\":\"い\",\"background\":\"live\"}",
                "{\"input\":\"う\",\"background\":\"live\"}",
                "{\"input\":\"え\",\"background\":\"live\"}",
                "{\"input\":\"お\"}"
            };
            for (String body : bodies) {
                HttpRequest request = HttpRequest
                        .newBuilder(URI.create("http://127.0.0.1:" + port + "/api/segment-convert"))
                        .header(AccessGuard.HEADER, "t")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
                answers.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                        .thenApply(HttpResponse::body));
                assertTrue(busy.firstStarted.await(5, TimeUnit.SECONDS));
                // the request reaches its place in the queue before the next one is sent
                Thread.sleep(300);
            }
            busy.release.countDown();
            for (CompletableFuture<String> answer : answers) {
                answer.get(5, TimeUnit.SECONDS);
            }
            assertEquals(List.of("あ", "お", "え"), busy.order, "what the model computed, in order");
            assertEquals(ModelGate.SUPERSEDED, answers.get(1).join());
            assertEquals(ModelGate.SUPERSEDED, answers.get(2).join());
        } finally {
            busy.release.countDown();
            server.stop(0);
            threads.shutdownNow();
            turns.close();
            model.close();
        }
    }

    /** A message of several lines, as a parser gives them, stays valid JSON. */
    @Test
    void theAnswerToAFailedRequestIsValidJson() {
        String message = "bad \"input\"\n\tat line 1 \\ 2";
        String answer = KanjiServer.errorJson(message);
        // JSON has no control character inside a string (gson reads one all the same)
        assertTrue(answer.chars().noneMatch(c -> c < 0x20), answer);
        assertEquals(message, JsonParser.parseString(answer).getAsJsonObject()
                .get("error").getAsString());
    }
}
