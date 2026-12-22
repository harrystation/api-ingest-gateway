package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;

class DataExecutionPoolTests {

    @Test
    void drainUsesMillisecondsRatherThanTreatingThemAsNanoseconds() throws Exception {
        Fixture f=fixture(1,1,30,5,1,1<<20,1<<20,2000,List.of(source(1,1,5,true)));
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);
        TaskHandle running=task(f,1,1,() -> {started.countDown();await(release);});
        var executor=Executors.newSingleThreadExecutor();
        try {
            f.pool().submit(running.task());assertTrue(started.await(5,TimeUnit.SECONDS));
            var stop=executor.submit(f.pool()::shutdownDataPlane);
            assertThrows(java.util.concurrent.TimeoutException.class,()->stop.get(200,TimeUnit.MILLISECONDS));
            assertEquals(null,running.error().get(),"drain budget must not expire after microseconds");
            release.countDown();stop.get(5,TimeUnit.SECONDS);awaitIdle(f.pool());
            assertEquals(null,running.error().get());
        } finally {release.countDown();executor.shutdownNow();f.pool().shutdown();}
    }

    @Test
    void dispatcherRejectsExpiredTaskEvenBeforeTimerCallbackRuns() throws Exception {
        Fixture f=fixture(1,2,30,5,1,1<<20,1<<20,2000,List.of(source(1,1,5,true)));
        var started=new CountDownLatch(1);var release=new CountDownLatch(1);
        var ran=new AtomicBoolean();
        TaskHandle first=task(f,1,1,()->{started.countDown();await(release);});
        TaskHandle expired=task(f,1,1,()->ran.set(true));
        try {
            f.pool().submit(first.task());assertTrue(started.await(5,TimeUnit.SECONDS));
            f.pool().submit(expired.task());
            // Its scheduled callback remains 30s away. Simulate a deadline
            // elapsed while the timer was unavailable, then free a worker.
            expired.task().queueDeadlineNanos=System.nanoTime()-1;
            release.countDown();awaitError(expired,"DATA_QUEUE_TIMEOUT",5000);awaitIdle(f.pool());
            assertFalse(ran.get());assertEquals(0,f.pool().queuedTaskCount());
            assertEquals(0,f.budget().retainedBytes());
        } finally {release.countDown();f.pool().shutdown();}
    }

    @Test
    void globalPermitAndQueueCapacityRejectBeyondConfiguredBound() throws Exception {
        Fixture fixture = fixture(1, 1, 30, 5, 2, 1 << 20, 1 << 20, 30_000, List.of(source(1, 2, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(releaseFirst);
        });
        TaskHandle second = task(fixture, 1, 1, () -> { });
        TaskHandle third = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(second.task());
            assertEquals(1, fixture.pool().queuedTaskCount());

            ApiException exception = assertThrows(
                ApiException.class,
                () -> fixture.pool().submit(third.task()));
            assertEquals("DATA_QUEUE_FULL", exception.getCode());
            assertEquals(429, exception.getStatus().value());
            assertEquals(2, exception.getRetryAfterSeconds());

            releaseFirst.countDown();
            awaitIdle(fixture.pool());
            assertEquals(0, fixture.pool().queuedTaskCount());
        } finally {
            releaseFirst.countDown();
            fixture.pool().shutdown();
            third.task().bodyReservation().release();
        }
    }

    @Test
    void saturatedSourceDoesNotBlockAnotherSource() throws Exception {
        Fixture fixture = fixture(2, 4, 30, 5, 1, 1 << 20, 1 << 20, 30_000,
            List.of(source(1, 1, 5, true), source(2, 1, 5, true)));
        CountDownLatch source1Started = new CountDownLatch(1);
        CountDownLatch releaseSource1 = new CountDownLatch(1);
        CountDownLatch source2Started = new CountDownLatch(1);
        AtomicBoolean queuedWorkRan = new AtomicBoolean();
        TaskHandle source1Running = task(fixture, 1, 1, () -> {
            source1Started.countDown();
            await(releaseSource1);
        });
        TaskHandle source1Queued = task(fixture, 1, 1, () -> queuedWorkRan.set(true));
        TaskHandle source2Running = task(fixture, 2, 1, source2Started::countDown);
        try {
            fixture.pool().submit(source1Running.task());
            assertTrue(source1Started.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(source1Queued.task());
            assertEquals(1, fixture.pool().queuedTaskCount());

            fixture.pool().submit(source2Running.task());
            assertTrue(source2Started.await(5, TimeUnit.SECONDS));
            assertFalse(queuedWorkRan.get());

            releaseSource1.countDown();
            awaitIdle(fixture.pool());
            assertTrue(queuedWorkRan.get());
        } finally {
            releaseSource1.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void sameSourceTasksRunConcurrentlyWithoutJvmTableSerialization() throws Exception {
        Fixture fixture = fixture(2, 2, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 2, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(release);
        });
        TaskHandle second = task(fixture, 1, 1, () -> {
            secondStarted.countDown();
            await(release);
        });
        try {
            fixture.pool().submit(first.task());
            fixture.pool().submit(second.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void sourceLimitIsClampedToHikariMax() throws Exception {
        Fixture fixture = fixture(2, 2, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 5, 1, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(release);
        });
        TaskHandle second = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(second.task());
            assertEquals(1, fixture.pool().queuedTaskCount());
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void queueTimeoutRemovesTaskAndReleasesBodyWithoutExecution() throws Exception {
        Fixture fixture = fixture(1, 1, 1, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicBoolean queuedWorkRan = new AtomicBoolean();
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(releaseFirst);
        });
        TaskHandle queued = task(fixture, 1, 1, () -> queuedWorkRan.set(true));
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(queued.task());
            long originalDeadline = queued.task().queueDeadlineNanos;
            fixture.setQueueTimeout(10);
            fixture.pool().refreshConfiguration();
            assertEquals(originalDeadline, queued.task().queueDeadlineNanos);
            awaitError(queued, "DATA_QUEUE_TIMEOUT", 5_000);
            assertEquals(0, fixture.pool().queuedTaskCount());
            assertTrue(queued.task().bodyReservation().isReleased());

            releaseFirst.countDown();
            awaitIdle(fixture.pool());
            assertFalse(queuedWorkRan.get());
        } finally {
            releaseFirst.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void queueCapacityZeroAllowsImmediateStartButNeverWaits() throws Exception {
        Fixture fixture = fixture(1, 0, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(releaseFirst);
        });
        TaskHandle rejected = task(fixture, 1, 1, () -> { });
        TaskHandle immediate = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            ApiException exception = assertThrows(
                ApiException.class,
                () -> fixture.pool().submit(rejected.task()));
            assertEquals("DATA_QUEUE_FULL", exception.getCode());
            assertEquals(0, fixture.pool().queuedTaskCount());

            releaseFirst.countDown();
            awaitIdle(fixture.pool());
            fixture.pool().submit(immediate.task());
            awaitCompleted(immediate, 5_000);
            assertEquals(0, fixture.pool().queuedTaskCount());
        } finally {
            releaseFirst.countDown();
            fixture.pool().shutdown();
            rejected.task().bodyReservation().release();
        }
    }

    @Test
    void queueMemoryBudgetIncludesQueuedAndInFlightBodies() throws Exception {
        Fixture fixture = fixture(1, 2, 30, 5, 1, 2, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(release);
        });
        TaskHandle second = task(fixture, 1, 1, () -> { });
        TaskHandle third = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(second.task());
            assertEquals(1, fixture.pool().queuedTaskCount());

            ApiException exception = assertThrows(
                ApiException.class,
                () -> fixture.pool().submit(third.task()));
            assertEquals("DATA_QUEUE_MEMORY_LIMIT", exception.getCode());
            assertEquals(429, exception.getStatus().value());
            assertEquals(1, exception.getRetryAfterSeconds());
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            fixture.pool().shutdown();
            third.task().bodyReservation().release();
        }
    }

    @Test
    void executionBudgetTimeoutDoesNotReleasePermitWhileWorkerStillRuns() throws Exception {
        Fixture fixture = fixture(1, 1, 30, 1, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle task = task(fixture, 1, 1, () -> {
            started.countDown();
            await(release);
        });
        try {
            fixture.pool().submit(task.task());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            awaitError(task, "TARGET_TIMEOUT", 5_000);
            assertEquals(1, fixture.pool().activeCount());
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void httpCancellationKeepsPermitUntilRunningWorkerReturns() throws Exception {
        Fixture fixture = fixture(1, 1, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle task = task(fixture, 1, 1, () -> {
            started.countDown();
            await(release);
        });
        try {
            fixture.pool().submit(task.task());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            fixture.pool().cancel(task.task());
            task.task().completion().error(new ApiException(
                org.springframework.http.HttpStatus.GATEWAY_TIMEOUT,
                "TARGET_TIMEOUT",
                "HTTP timeout"));
            awaitError(task, "TARGET_TIMEOUT", 2_000);
            assertEquals(1, fixture.pool().activeCount());
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void disablingSourceCancelsQueuedWorkAndRejectsNewWork() throws Exception {
        Fixture fixture = fixture(1, 2, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch runningStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean queuedWorkRan = new AtomicBoolean();
        TaskHandle running = task(fixture, 1, 1, () -> {
            runningStarted.countDown();
            await(release);
        });
        TaskHandle queued = task(fixture, 1, 1, () -> queuedWorkRan.set(true));
        TaskHandle rejected = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(running.task());
            assertTrue(runningStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(queued.task());
            fixture.pool().onDataSourceChanged(fixture.record(1, 1, 5, false));
            awaitError(queued, "DATASOURCE_UNAVAILABLE", 2_000);
            assertEquals(0, fixture.pool().queuedTaskCount());
            assertFalse(queuedWorkRan.get());

            ApiException exception = assertThrows(
                ApiException.class,
                () -> fixture.pool().submit(rejected.task()));
            assertEquals("DATASOURCE_UNAVAILABLE", exception.getCode());
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            fixture.pool().shutdown();
            rejected.task().bodyReservation().release();
        }
    }

    @Test
    void shutdownCancelsQueuedWorkButDrainsRunningWork() throws Exception {
        Fixture fixture = fixture(1, 2, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle running = task(fixture, 1, 1, () -> {
            started.countDown();
            await(release);
        });
        TaskHandle queued = task(fixture, 1, 1, () -> { });
        TaskHandle afterDrain = task(fixture, 1, 1, () -> { });
        ExecutorService shutdownExecutor = Executors.newSingleThreadExecutor();
        try {
            fixture.pool().submit(running.task());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(queued.task());
            Future<?> shutdown = shutdownExecutor.submit(fixture.pool()::shutdownDataPlane);
            awaitError(queued, "SERVICE_DRAINING", 5_000);
            assertEquals(0, fixture.pool().queuedTaskCount());

            ApiException rejection = assertThrows(
                ApiException.class,
                () -> fixture.pool().submit(afterDrain.task()));
            assertEquals("SERVICE_DRAINING", rejection.getCode());
            assertEquals(503, rejection.getStatus().value());
            assertEquals(1, fixture.pool().activeCount());
            assertFalse(shutdown.isDone());

            release.countDown();
            shutdown.get(5, TimeUnit.SECONDS);
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            shutdownExecutor.shutdownNow();
            fixture.pool().shutdown();
            afterDrain.task().bodyReservation().release();
        }
    }

    @Test
    void shutdownTimeoutReportsRemainingWorkerAndStillHoldsPermit() throws Exception {
        Fixture fixture = fixture(1, 1, 30, 5, 1, 1 << 20, 1 << 20, 200, List.of(source(1, 1, 5, true)));
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskHandle running = task(fixture, 1, 1, () -> {
            started.countDown();
            await(release);
        });
        ExecutorService shutdownExecutor = Executors.newSingleThreadExecutor();
        try {
            fixture.pool().submit(running.task());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Future<?> shutdown = shutdownExecutor.submit(fixture.pool()::shutdownDataPlane);
            shutdown.get(6, TimeUnit.SECONDS);
            awaitError(running, "SERVICE_DRAINING", 100);
            assertEquals(1, fixture.pool().activeCount());
            release.countDown();
            awaitIdle(fixture.pool());
        } finally {
            release.countDown();
            shutdownExecutor.shutdownNow();
            fixture.pool().shutdown();
        }
    }

    @Test
    void perSourceLimitIncreaseAndDecreaseAreAppliedWithoutKillingRunningWork() throws Exception {
        Fixture fixture = fixture(2, 2, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 1, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(releaseFirst);
        });
        TaskHandle second = task(fixture, 1, 1, () -> {
            secondStarted.countDown();
            await(releaseSecond);
        });
        TaskHandle third = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(second.task());
            assertEquals(1, fixture.pool().queuedTaskCount());

            fixture.pool().onDataSourceChanged(fixture.record(1, 2, 5, true));
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertEquals(2, fixture.pool().activeCount());

            fixture.pool().onDataSourceChanged(fixture.record(1, 1, 5, true));
            fixture.pool().submit(third.task());
            assertEquals(1, fixture.pool().queuedTaskCount());
            releaseFirst.countDown();
            releaseSecond.countDown();
            awaitIdle(fixture.pool());
            awaitCompleted(third, 5_000);
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            fixture.pool().shutdown();
        }
    }

    @Test
    void dynamicGlobalLimitIncreaseDispatchesQueuedWorkAndDecreaseDoesNotKillRunningWork() throws Exception {
        Fixture fixture = fixture(1, 2, 30, 5, 1, 1 << 20, 1 << 20, 30_000, List.of(source(1, 2, 5, true)));
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        TaskHandle first = task(fixture, 1, 1, () -> {
            firstStarted.countDown();
            await(releaseFirst);
        });
        TaskHandle second = task(fixture, 1, 1, () -> {
            secondStarted.countDown();
            await(releaseSecond);
        });
        TaskHandle third = task(fixture, 1, 1, () -> { });
        try {
            fixture.pool().submit(first.task());
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            fixture.pool().submit(second.task());
            assertEquals(1, fixture.pool().queuedTaskCount());

            fixture.setGlobalMax(2);
            fixture.pool().refreshConfiguration();
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            assertEquals(2, fixture.pool().activeCount());

            fixture.setGlobalMax(1);
            fixture.pool().submit(third.task());
            assertEquals(1, fixture.pool().queuedTaskCount());
            assertFalse(third.task().completion().isCompleted());

            releaseFirst.countDown();
            releaseSecond.countDown();
            awaitIdle(fixture.pool());
            awaitCompleted(third, 5_000);
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            fixture.pool().shutdown();
        }
    }

    private static Fixture fixture(
        int globalMax,
        int queueCapacity,
        int queueTimeoutSeconds,
        int executionBudgetSeconds,
        int retryAfter,
        long queueMemoryBytes,
        long intakeMemoryBytes,
        long shutdownDrainMillis,
        List<TestSource> testSources
    ) {
        SystemConfigService config = mock(SystemConfigService.class);
        stubDynamic(config, globalMax, queueTimeoutSeconds, executionBudgetSeconds, retryAfter);
        DataSchedulingSettings settings = new DataSchedulingSettings(
            config,
            queueCapacity,
            queueMemoryBytes,
            intakeMemoryBytes,
            50_000,
            shutdownDrainMillis);
        DataPlaneMetrics metrics = new DataPlaneMetrics();
        DataBodyBudget budget = new DataBodyBudget(settings, metrics, intakeMemoryBytes, queueMemoryBytes);
        DataSourceRepository repository = mock(DataSourceRepository.class);
        Map<Long, DataSourceRecord> records = new LinkedHashMap<>();
        for (TestSource source : testSources) {
            DataSourceRecord record = sourceRecord(source.id(), source.maxConcurrency(), source.poolMax(), source.enabled());
            records.put(source.id(), record);
            when(repository.findById(source.id())).thenReturn(Optional.of(record));
        }
        DataExecutionPool pool = new DataExecutionPool(settings, repository, metrics);
        return new Fixture(config, settings, metrics, budget, pool, records);
    }

    private static void stubDynamic(
        SystemConfigService config,
        int globalMax,
        int queueTimeoutSeconds,
        int executionBudgetSeconds,
        int retryAfter
    ) {
        when(config.getInt(eq(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY), anyInt())).thenReturn(globalMax);
        when(config.getInt(eq(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS), anyInt())).thenReturn(queueTimeoutSeconds);
        when(config.getInt(eq(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS), anyInt())).thenReturn(executionBudgetSeconds);
        when(config.getInt(eq(ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS), anyInt())).thenReturn(retryAfter);
        when(config.getInt(eq(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT), anyInt())).thenReturn(20);
    }

    private static DataSourceRecord sourceRecord(long id, int maxConcurrency, int poolMax, boolean enabled) {
        return new DataSourceRecord(
            id,
            "scheduler-test-" + id,
            "h2",
            null,
            "jdbc:h2:mem:scheduler-test-" + id,
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            poolMax,
            0,
            maxConcurrency,
            3000,
            null,
            enabled,
            1,
            null,
            null);
    }

    private static TestSource source(long id, int maxConcurrency, int poolMax, boolean enabled) {
        return new TestSource(id, maxConcurrency, poolMax, enabled);
    }

    private static TaskHandle task(Fixture fixture, long sourceId, int bodySize, Runnable work) {
        DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>(5000L);
        AtomicReference<ApiException> error = new AtomicReference<>();
        DataTaskCompletion completion = new DataTaskCompletion(deferred, exception -> {
            error.set(exception);
            return ResponseEntity.status(exception.getStatus()).build();
        });
        QueuedRequestGuard guard = new QueuedRequestGuard(deferred, () -> {
            work.run();
            completion.success(ResponseEntity.ok().build());
        });
        DataBodyReservation reservation = fixture.budget().beginIntake();
        reservation.addIntake(bodySize);
        DataRequestTask task = new DataRequestTask(
            sourceId,
            new byte[bodySize],
            reservation,
            "trace",
            completion,
            guard);
        return new TaskHandle(task, error);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch timeout");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", ex);
        }
    }

    private static void awaitError(TaskHandle task, String code, long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            ApiException error = task.error().get();
            if (error != null) {
                assertEquals(code, error.getCode());
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("expected error " + code + " but got " + task.error().get());
    }

    private static void awaitCompleted(TaskHandle task, long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (task.task().completion().isCompleted()) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("task did not complete");
    }

    private static void awaitIdle(DataExecutionPool pool) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (pool.activeCount() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(0, pool.activeCount());
    }

    private record TestSource(long id, int maxConcurrency, int poolMax, boolean enabled) {
    }

    private record Fixture(
        SystemConfigService config,
        DataSchedulingSettings settings,
        DataPlaneMetrics metrics,
        DataBodyBudget budget,
        DataExecutionPool pool,
        Map<Long, DataSourceRecord> records
    ) {
        void setGlobalMax(int value) {
            when(config.getInt(eq(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY), anyInt())).thenReturn(value);
        }

        void setQueueTimeout(int seconds) {
            when(config.getInt(eq(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS), anyInt())).thenReturn(seconds);
        }

        DataSourceRecord record(long id, int maxConcurrency, int poolMax, boolean enabled) {
            return sourceRecord(id, maxConcurrency, poolMax, enabled);
        }
    }

    private record TaskHandle(DataRequestTask task, AtomicReference<ApiException> error) {
    }
}
