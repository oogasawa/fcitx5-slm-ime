package com.github.oogasawa.slmime.dataprocessing.plan.strategy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The wait for a detached script of the pod. */
class ZenzaiPodRunnerAwaitTest {

    @Test
    void aCallThatKeepsFailingEndsTheWaitWithAnError() {
        AtomicInteger calls = new AtomicInteger();
        assertThrows(IOException.class, () -> ZenzaiPodRunner.await("run", 0, name -> {
            if (calls.incrementAndGet() > 1000) {
                throw new IllegalStateException("still waiting after 1000 failed calls");
            }
            return new ZenzaiPodRunner.Kubectl(1, "connection refused");
        }));
    }

    @Test
    void aScriptThatHasNotEndedIsWaitedForAndItsStatusIsReturned() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        int status = ZenzaiPodRunner.await("run", 0, name ->
                calls.incrementAndGet() < 3 ? new ZenzaiPodRunner.Kubectl(0, "\n") : new ZenzaiPodRunner.Kubectl(0, "7\n"));
        assertEquals(7, status);
    }
}
