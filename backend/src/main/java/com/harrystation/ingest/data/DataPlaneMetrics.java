package com.harrystation.ingest.data;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * In-process data-plane metrics. Labels are deliberately limited to numeric
 * source ids; request ids, token values, table names and SQL never become
 * metric labels.
 */
@Component
public class DataPlaneMetrics {

    private final AtomicInteger intakeActive = new AtomicInteger();
    private final AtomicInteger globalActive = new AtomicInteger();
    private final AtomicInteger queueSize = new AtomicInteger();
    private final AtomicLong queueBytes = new AtomicLong();
    private final Map<Long, AtomicInteger> sourceActive = new ConcurrentHashMap<>();

    private final AtomicLong intakeBusy = new AtomicLong();
    private final AtomicLong intakeMemoryLimited = new AtomicLong();
    private final AtomicLong payloadTooLarge = new AtomicLong();
    private final AtomicLong queueFull = new AtomicLong();
    private final AtomicLong queueMemoryLimited = new AtomicLong();
    private final AtomicLong queueTimedOut = new AtomicLong();
    private final AtomicLong queueCancelledBySource = new AtomicLong();
    private final AtomicLong queueCancelledByShutdown = new AtomicLong();
    private final AtomicLong executionTimedOut = new AtomicLong();
    private final AtomicLong cancellationRequested = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong executedCount = new AtomicLong();
    private final AtomicLong queueWaitNanos = new AtomicLong();
    private final AtomicLong executionNanos = new AtomicLong();
    private final AtomicLong shutdownRemainingQueue = new AtomicLong();
    private final AtomicLong shutdownRemainingActive = new AtomicLong();

    public void intakeStarted() {
        intakeActive.incrementAndGet();
    }

    public void intakeFinished() {
        intakeActive.updateAndGet(value -> Math.max(0, value - 1));
    }

    public void intakeBusy() {
        intakeBusy.incrementAndGet();
    }

    public void intakeMemoryLimited() {
        intakeMemoryLimited.incrementAndGet();
    }

    public void payloadTooLarge() {
        payloadTooLarge.incrementAndGet();
    }

    public void queueEnqueued(long bytes) {
        queueSize.incrementAndGet();
        queueBytes.addAndGet(Math.max(0L, bytes));
    }

    public void queueDequeued(long bytes) {
        queueSize.updateAndGet(value -> Math.max(0, value - 1));
        queueBytes.updateAndGet(value -> Math.max(0L, value - Math.max(0L, bytes)));
    }

    public void queueFull() {
        queueFull.incrementAndGet();
    }

    public void queueMemoryLimited() {
        queueMemoryLimited.incrementAndGet();
    }

    public void queueTimedOut() {
        queueTimedOut.incrementAndGet();
    }

    public void queueCancelledBySource() {
        queueCancelledBySource.incrementAndGet();
    }

    public void queueCancelledByShutdown() {
        queueCancelledByShutdown.incrementAndGet();
    }

    public void executionStarted(long sourceId) {
        globalActive.incrementAndGet();
        sourceActive.computeIfAbsent(sourceId, ignored -> new AtomicInteger()).incrementAndGet();
    }

    public void executionFinished(long sourceId, long queueWaitNanosValue, long executionNanosValue) {
        globalActive.updateAndGet(value -> Math.max(0, value - 1));
        sourceActive.computeIfAbsent(sourceId, ignored -> new AtomicInteger())
            .updateAndGet(value -> Math.max(0, value - 1));
        completed.incrementAndGet();
        executedCount.incrementAndGet();
        queueWaitNanos.addAndGet(Math.max(0L, queueWaitNanosValue));
        executionNanos.addAndGet(Math.max(0L, executionNanosValue));
    }

    public void executionTimedOut() {
        executionTimedOut.incrementAndGet();
    }

    public void cancellationRequested() {
        cancellationRequested.incrementAndGet();
    }

    public void shutdownProgress(int queued, int active) {
        shutdownRemainingQueue.set(queued);
        shutdownRemainingActive.set(active);
    }

    public int intakeActive() {
        return intakeActive.get();
    }

    public int globalActive() {
        return globalActive.get();
    }

    public int queueSize() {
        return queueSize.get();
    }

    public long queueBytes() {
        return queueBytes.get();
    }

    public Map<Long, Integer> sourceActive() {
        Map<Long, Integer> result = new LinkedHashMap<>();
        sourceActive.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> result.put(entry.getKey(), entry.getValue().get()));
        return result;
    }

    public long intakeBusyRejections() { return intakeBusy.get(); }
    public long intakeMemoryRejections() { return intakeMemoryLimited.get(); }
    public long payloadTooLargeRejections() { return payloadTooLarge.get(); }
    public long queueFullRejections() { return queueFull.get(); }
    public long queueMemoryRejections() { return queueMemoryLimited.get(); }
    public long queueTimeoutCount() { return queueTimedOut.get(); }
    public long sourceQueueCancelCount() { return queueCancelledBySource.get(); }
    public long shutdownQueueCancelCount() { return queueCancelledByShutdown.get(); }
    public long executionTimeoutCount() { return executionTimedOut.get(); }
    public long cancellationCount() { return cancellationRequested.get(); }
    public long completedCount() { return completed.get(); }
    public long executedCount() { return executedCount.get(); }
    public long queueWaitNanosTotal() { return queueWaitNanos.get(); }
    public long executionNanosTotal() { return executionNanos.get(); }
    public long shutdownRemainingQueue() { return shutdownRemainingQueue.get(); }
    public long shutdownRemainingActive() { return shutdownRemainingActive.get(); }
}
