package com.github.oogasawa.slmime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.scivicslab.pojoactor.core.ActorRef;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A key's request goes before the background ones waiting, and of a lane's background requests only the newest. */
class ModelGateTest {

    /** A model that takes one request at a time and notes the order it took them in. */
    private static final class SlowModel {
        final List<String> order = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch firstStarted = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        int running;
        int mostRunning;

        String handle(String body) throws InterruptedException {
            synchronized (this) {
                running++;
                mostRunning = Math.max(mostRunning, running);
            }
            order.add(body);
            firstStarted.countDown();
            release.await(10, TimeUnit.SECONDS);
            Thread.sleep(20);
            synchronized (this) {
                running--;
            }
            return "{\"output\":\"" + body.replace("\"", "'") + "\"}";
        }
    }

    private static int waiting(ActorRef<ModelTurns> turns) {
        return Actors.ask(turns, ModelTurns::waiting);
    }

    private static void awaitWaiting(ActorRef<ModelTurns> turns, int n) throws InterruptedException {
        for (int i = 0; i < 500 && waiting(turns) < n; i++) {
            Thread.sleep(10);
        }
        assertEquals(n, waiting(turns), "requests waiting for their turn");
    }

    @Test
    void aKeysRequestOvertakesTheBackgroundOnesAndOnlyTheNewestOfALaneIsServed() throws Exception {
        ActorRef<ModelTurns> turns = new ActorRef<>("turns", new ModelTurns());
        ModelGate gate = new ModelGate(turns);
        SlowModel model = new SlowModel();
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        try {
            String running = "{\"input\":\"a\",\"background\":\"live\"}";
            String live1 = "{\"input\":\"ab\",\"background\":\"live\"}";
            String head = "{\"input\":\"x\",\"background\":\"head\"}";
            String live2 = "{\"input\":\"abc\",\"background\":\"live\"}";
            String space = "{\"input\":\"abc\"}";
            Future<String> first = threads.submit(() -> gate.answer(running, model::handle));
            assertTrue(model.firstStarted.await(5, TimeUnit.SECONDS));
            Future<String> superseded = threads.submit(() -> gate.answer(live1, model::handle));
            awaitWaiting(turns, 1);
            Future<String> headAnswer = threads.submit(() -> gate.answer(head, model::handle));
            awaitWaiting(turns, 2);
            Future<String> newest = threads.submit(() -> gate.answer(live2, model::handle));
            // the older live request is answered at once, without the model, while the first is still running
            assertEquals(ModelGate.SUPERSEDED, superseded.get(5, TimeUnit.SECONDS));
            Future<String> key = threads.submit(() -> gate.answer(space, model::handle));
            awaitWaiting(turns, 3);
            model.release.countDown();
            first.get(5, TimeUnit.SECONDS);
            key.get(5, TimeUnit.SECONDS);
            headAnswer.get(5, TimeUnit.SECONDS);
            newest.get(5, TimeUnit.SECONDS);
            assertEquals(List.of(running, space, head, live2), model.order, "the order the model took them in");
            assertEquals(1, model.mostRunning, "one request at a time");
            assertEquals(0, waiting(turns));
        } finally {
            threads.shutdownNow();
            turns.close();
        }
    }

    @Test
    void requestsWithoutTheMarkAreTakenInTheOrderTheyCame() throws Exception {
        ActorRef<ModelTurns> turns = new ActorRef<>("turns", new ModelTurns());
        ModelGate gate = new ModelGate(turns);
        SlowModel model = new SlowModel();
        ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<String>> answers = new ArrayList<>();
            answers.add(threads.submit(() -> gate.answer("{\"input\":\"0\"}", model::handle)));
            assertTrue(model.firstStarted.await(5, TimeUnit.SECONDS));
            for (int i = 1; i <= 3; i++) {
                String body = "{\"input\":\"" + i + "\"}";
                answers.add(threads.submit(() -> gate.answer(body, model::handle)));
                awaitWaiting(turns, i);
            }
            model.release.countDown();
            for (Future<String> answer : answers) {
                assertTrue(answer.get(5, TimeUnit.SECONDS).contains("output"), "never superseded");
            }
            assertEquals(List.of("{\"input\":\"0\"}", "{\"input\":\"1\"}", "{\"input\":\"2\"}", "{\"input\":\"3\"}"),
                    model.order);
        } finally {
            threads.shutdownNow();
            turns.close();
        }
    }

    @Test
    void theTurnIsGivenBackWhenTheRequestFails() throws Exception {
        ActorRef<ModelTurns> turns = new ActorRef<>("turns", new ModelTurns());
        ModelGate gate = new ModelGate(turns);
        try {
            try {
                gate.answer("{\"input\":\"a\"}", body -> {
                    throw new IllegalStateException("model failed");
                });
            } catch (IllegalStateException expected) {
                // as the server answers 500
            }
            CompletableFuture<String> next = CompletableFuture.supplyAsync(() -> {
                try {
                    return gate.answer("{\"input\":\"b\"}", body -> "ok");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, Executors.newVirtualThreadPerTaskExecutor());
            assertEquals("ok", next.get(5, TimeUnit.SECONDS));
        } finally {
            turns.close();
        }
    }

    @Test
    void theMarkNamesTheLane() {
        assertNull(ModelGate.lane("{\"input\":\"a\"}"));
        assertNull(ModelGate.lane("{\"input\":\"a\",\"background\":false}"));
        assertNull(ModelGate.lane("not json"));
        assertEquals(ModelTurns.DEFAULT_LANE, ModelGate.lane("{\"background\":true}"));
        assertEquals("live", ModelGate.lane("{\"background\":\"live\"}"));
    }
}
