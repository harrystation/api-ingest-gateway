package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DataExecutionPoolTests {

    @Test
    void queueCapacityRejectsBeyondConfiguredBound() throws Exception {
        DataExecutionPool pool = new DataExecutionPool(1, 1, 3);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch completed = new CountDownLatch(2);
        try {
            pool.execute(() -> {
                firstStarted.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } finally {
                    completed.countDown();
                }
            });
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            pool.execute(completed::countDown);
            assertEquals(1, pool.queuedTaskCount());
            assertEquals(3, pool.retryAfterSeconds());

            assertThrows(
                RejectedExecutionException.class,
                () -> pool.execute(completed::countDown));

            release.countDown();
            assertTrue(completed.await(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdown();
        }
    }
}
