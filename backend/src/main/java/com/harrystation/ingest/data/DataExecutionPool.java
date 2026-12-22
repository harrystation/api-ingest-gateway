package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import jakarta.annotation.PreDestroy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Unified bounded scheduler for both data APIs.
 *
 * <p>Global and per-source permits are taken only when a task is about to run.
 * A saturated source stays in its own FIFO queue and never occupies a worker
 * while waiting for that source's permit. The ready-source deque rotates one
 * task per source per pass, so a continuously busy source cannot starve other
 * sources. The scheduler has no unbounded secondary queue and never uses
 * CallerRunsPolicy.</p>
 */
@Component
public class DataExecutionPool {

    private static final Logger log = LoggerFactory.getLogger(DataExecutionPool.class);
    private static final int HARD_MAX_WORKERS = 100;
    private static final int CANCEL_WORKERS = 2;
    private static final int CANCEL_QUEUE = 64;
    private static final long CLEANUP_GRACE_NANOS = TimeUnit.SECONDS.toNanos(2);

    private final DataSchedulingSettings settings;
    private final DataSourceRepository dataSourceRepository;
    private final DataPlaneMetrics metrics;

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition taskFinished = lock.newCondition();
    private final Map<Long, SourceState> sources = new ConcurrentHashMap<>();
    private final ArrayDeque<Long> readySources = new ArrayDeque<>();
    private final Set<DataRequestTask> running = new HashSet<>();
    private int globalActive;
    private int queueCount;
    private long queuedBytes;
    private volatile boolean draining;
    private final AtomicBoolean shutdownStarted = new AtomicBoolean();
    private final AtomicBoolean executorsClosed = new AtomicBoolean();

    private final ThreadPoolExecutor workerExecutor;
    private final ScheduledThreadPoolExecutor timer;
    private final ThreadPoolExecutor cancellationExecutor;

    @Autowired
    public DataExecutionPool(
        DataSchedulingSettings settings,
        DataSourceRepository dataSourceRepository,
        DataPlaneMetrics metrics
    ) {
        this.settings = settings;
        this.dataSourceRepository = dataSourceRepository;
        this.metrics = metrics;
        AtomicInteger workerSequence = new AtomicInteger();
        this.workerExecutor = new ThreadPoolExecutor(
            0,
            HARD_MAX_WORKERS,
            60L,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            runnable -> {
                Thread thread = new Thread(
                    runnable,
                    "data-exec-" + workerSequence.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
        this.timer = new ScheduledThreadPoolExecutor(1, daemonFactory("data-timer-"));
        this.timer.setRemoveOnCancelPolicy(true);
        this.timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        AtomicInteger cancelSequence = new AtomicInteger();
        this.cancellationExecutor = new ThreadPoolExecutor(
            CANCEL_WORKERS,
            CANCEL_WORKERS,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(CANCEL_QUEUE),
            runnable -> {
                Thread thread = new Thread(
                    runnable,
                    "data-cancel-" + cancelSequence.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Submit an admitted request. Ownership of the body reservation moves to
     * the scheduler only after all admission checks succeed.
     */
    public void submit(DataRequestTask task) {
        SourceState source = resolveSource(task.dataSourceId());
        List<DataRequestTask> submissionFailures = new ArrayList<>();
        lock.lock();
        try {
            if (draining) {
                reject(task, "service_draining");
                throw serviceDraining("服务正在停机，暂不接收数据请求");
            }
            if (source == null || !source.enabled) {
                reject(task, "datasource_unavailable");
                throw datasourceUnavailable();
            }
            long now = System.nanoTime();
            task.enqueuedNanos = now;
            task.queueDeadlineNanos = now + settings.queueTimeoutNanos();
            int capacity = settings.queueCapacity();
            if (capacity == 0) {
                int globalLimit = settings.globalMaxConcurrency();
                if (globalActive >= globalLimit || source.active >= source.limit) {
                    metrics.queueFull();
                    reject(task, "queue_full");
                    throw queueFull();
                }
                if (!task.bodyReservation().transferToRetained()) {
                    metrics.queueMemoryLimited();
                    reject(task, "queue_memory_limit");
                    throw queueMemory();
                }
                if (!startTaskLocked(task, source)) {
                    throw serviceUnavailable();
                }
                return;
            }
            if (queueCount >= capacity) {
                metrics.queueFull();
                reject(task, "queue_full");
                throw queueFull();
            }
            if (!task.bodyReservation().transferToRetained()) {
                metrics.queueMemoryLimited();
                reject(task, "queue_memory_limit");
                throw queueMemory();
            }
            source.queue.addLast(task);
            addReady(source);
            queueCount++;
            queuedBytes += task.body().length;
            metrics.queueEnqueued(task.body().length);
            task.queueTimeoutFuture = timer.schedule(
                () -> expireQueued(task),
                Math.max(0L, task.queueDeadlineNanos - System.nanoTime()),
                TimeUnit.NANOSECONDS);
            dispatchLocked(submissionFailures);
        } finally {
            lock.unlock();
        }
        completeSubmissionFailures(submissionFailures);
    }

    /**
     * Cancel a task that has not started, or request best-effort cancellation
     * of a started task. The caller owns any HTTP response written for a
     * timeout/disconnect; this method only coordinates resources.
     */
    public void cancel(DataRequestTask task) {
        DataExecutionControl control = null;
        boolean canceledQueued = false;
        lock.lock();
        try {
            if (task.state == DataRequestTask.State.QUEUED) {
                SourceState source = sources.get(task.dataSourceId());
                if (source != null) {
                    removeQueuedLocked(source, task);
                }
                task.state = DataRequestTask.State.CANCELLED;
                cancelTimeoutFuture(task);
                task.guard().cancelBeforeStart();
                task.bodyReservation().release();
                canceledQueued = true;
            } else if (task.state == DataRequestTask.State.RUNNING) {
                task.guard().cancelBeforeStart();
                control = task.executionControlSlot().get();
            }
        } finally {
            lock.unlock();
        }
        if (canceledQueued) {
            metrics.cancellationRequested();
            log.warn(
                "Queued data task canceled by HTTP terminal state, traceId={}, sourceId={}",
                task.traceId(),
                task.dataSourceId());
        }
        if (control != null) {
            control.cancelFromHttp("http_terminal");
        }
    }

    public void onDataSourceChanged(DataSourceRecord record) {
        if (record == null || record.id() == null) {
            return;
        }
        SourceState source = sources.computeIfAbsent(
            record.id(),
            ignored -> new SourceState(
                record.id(),
                clampSourceLimit(record.maxConcurrency(), record.poolMax()),
                record.enabled()));
        List<DataRequestTask> cancelled = new ArrayList<>();
        List<DataRequestTask> submissionFailures = new ArrayList<>();
        lock.lock();
        try {
            source.limit = clampSourceLimit(record.maxConcurrency(), record.poolMax());
            source.enabled = record.enabled();
            if (!source.enabled) {
                cancelQueuedForSourceLocked(source, cancelled, false);
            } else {
                addReady(source);
                dispatchLocked(submissionFailures);
            }
        } finally {
            lock.unlock();
        }
        logQueuedCancellations(cancelled, "data_source_unavailable");
        completeWithError(cancelled, datasourceUnavailable());
        completeSubmissionFailures(submissionFailures);
    }

    public void onDataSourceDeleted(long dataSourceId) {
        SourceState source = sources.get(dataSourceId);
        if (source == null) {
            return;
        }
        List<DataRequestTask> cancelled = new ArrayList<>();
        lock.lock();
        try {
            source.enabled = false;
            cancelQueuedForSourceLocked(source, cancelled, false);
        } finally {
            lock.unlock();
        }
        logQueuedCancellations(cancelled, "data_source_deleted");
        completeWithError(cancelled, datasourceUnavailable());
    }

    public void refreshConfiguration() {
        List<DataRequestTask> submissionFailures = new ArrayList<>();
        lock.lock();
        try {
            dispatchLocked(submissionFailures);
        } finally {
            lock.unlock();
        }
        completeSubmissionFailures(submissionFailures);
    }

    public void ensureAdmissionOpen() {
        if (draining) {
            throw serviceDraining("服务正在停机，暂不接收数据请求");
        }
    }

    public boolean isDraining() {
        return draining;
    }

    public long asyncTimeoutMillis() {
        return settings.asyncTimeoutMillis();
    }

    public int retryAfterSeconds() {
        return settings.retryAfterSeconds();
    }

    public int activeCount() {
        lock.lock();
        try {
            return globalActive;
        } finally {
            lock.unlock();
        }
    }

    public int queuedTaskCount() {
        lock.lock();
        try {
            return queueCount;
        } finally {
            lock.unlock();
        }
    }

    public long queuedBytes() {
        lock.lock();
        try {
            return queuedBytes;
        } finally {
            lock.unlock();
        }
    }

    public int maxConcurrency() {
        return settings.globalMaxConcurrency();
    }

    public java.util.Map<Long, Integer> sourceLimits() {
        lock.lock();
        try {
            java.util.Map<Long, Integer> limits = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<Long, SourceState> entry : sources.entrySet()) {
                limits.put(entry.getKey(), entry.getValue().limit);
            }
            return limits;
        } finally {
            lock.unlock();
        }
    }

    public int queueCapacity() {
        return settings.queueCapacity();
    }

    /**
     * Worker submission seam. Tests may spy this method to hold a dispatched
     * worker and deterministically prove queue/permit behavior.
     */
    public void execute(Runnable worker) {
        workerExecutor.execute(worker);
    }

    /**
     * Explicit shutdown sequence. Bean destruction order is coordinated by
     * DataPlaneLifecycle: admission and draining happen while target pools are
     * still open; pools and driver classloaders are closed by that coordinator
     * before the scheduler's auxiliary threads are closed.
     */
    public void shutdownDataPlane() {
        if (!shutdownStarted.compareAndSet(false, true)) {
            return;
        }
        List<DataRequestTask> cancelledQueued = new ArrayList<>();
        lock.lock();
        try {
            draining = true;
            for (SourceState source : sources.values()) {
                cancelQueuedForSourceLocked(source, cancelledQueued, true);
            }
            metrics.shutdownProgress(queueCount, running.size());
        } finally {
            lock.unlock();
        }
        logQueuedCancellations(cancelledQueued, "shutdown");
        completeWithError(cancelledQueued, serviceDraining("服务停机，排队请求未执行"));

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settings.shutdownDrainMillis());
        List<DataRequestTask> runningAtTimeout = new ArrayList<>();
        lock.lock();
        try {
            while (globalActive > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    taskFinished.awaitNanos(remaining);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (globalActive > 0) {
                runningAtTimeout.addAll(running);
            }
            metrics.shutdownProgress(0, running.size());
        } finally {
            lock.unlock();
        }

        if (!runningAtTimeout.isEmpty()) {
            for (DataRequestTask task : runningAtTimeout) {
                if (!task.completion().isCompleted()) {
                    task.completion().error(serviceDraining(
                        "服务停机超时；在途操作结果需核实，禁止盲目重试"));
                }
                task.guard().cancelBeforeStart();
            }
            for (DataRequestTask task : runningAtTimeout) {
                DataExecutionControl control = task.executionControlSlot().get();
                if (control != null) {
                    control.abortAfterDrainTimeout("shutdown_drain_timeout");
                }
            }
            awaitCleanupGrace();
        }

        lock.lock();
        try {
            if (running.isEmpty()) {
                metrics.shutdownProgress(0, 0);
            } else {
                metrics.shutdownProgress(0, running.size());
                log.error(
                    "Data plane shutdown left {} in-flight task(s) after drain and cleanup grace",
                    running.size());
            }
        } finally {
            lock.unlock();
        }
    }

    @PreDestroy
    public void shutdown() {
        shutdownDataPlane();
        closeExecutors();
    }

    public void closeExecutors() {
        if (!executorsClosed.compareAndSet(false, true)) {
            return;
        }
        workerExecutor.shutdownNow();
        timer.shutdownNow();
        cancellationExecutor.shutdownNow();
    }

    private void awaitCleanupGrace() {
        long deadline = System.nanoTime() + CLEANUP_GRACE_NANOS;
        lock.lock();
        try {
            while (globalActive > 0) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    taskFinished.awaitNanos(remaining);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } finally {
            lock.unlock();
        }
    }

    private void expireQueued(DataRequestTask task) {
        List<DataRequestTask> expired = new ArrayList<>();
        lock.lock();
        try {
            if (task.state != DataRequestTask.State.QUEUED) {
                return;
            }
            SourceState source = sources.get(task.dataSourceId());
            if (source != null) {
                removeQueuedLocked(source, task);
            }
            task.state = DataRequestTask.State.CANCELLED;
            cancelTimeoutFuture(task);
            task.guard().cancelBeforeStart();
            task.bodyReservation().release();
            metrics.queueTimedOut();
            expired.add(task);
        } finally {
            lock.unlock();
        }
        for (DataRequestTask queued : expired) {
            log.warn(
                "Data queue timeout, traceId={}, sourceId={}, queuedMs={}",
                queued.traceId(),
                queued.dataSourceId(),
                Math.max(0L, (System.nanoTime() - queued.enqueuedNanos) / 1_000_000L));
            queued.completion().error(queueTimeout());
        }
    }

    private void dispatchLocked(List<DataRequestTask> submissionFailures) {
        if (draining) {
            return;
        }
        int globalLimit = settings.globalMaxConcurrency();
        while (globalActive < globalLimit && !readySources.isEmpty()) {
            int sourcesToInspect = readySources.size();
            boolean startedAny = false;
            for (int i = 0; i < sourcesToInspect && globalActive < globalLimit; i++) {
                Long sourceId = readySources.pollFirst();
                if (sourceId == null) {
                    break;
                }
                SourceState source = sources.get(sourceId);
                if (source == null) {
                    continue;
                }
                source.inReady = false;
                if (!source.enabled || source.queue.isEmpty()) {
                    continue;
                }
                if (source.active >= source.limit) {
                    addReady(source);
                    continue;
                }
                DataRequestTask task = source.queue.pollFirst();
                queueCount--;
                queuedBytes -= task.body().length;
                metrics.queueDequeued(task.body().length);
                cancelTimeoutFuture(task);
                // Timer callbacks can be delayed: the dispatcher must enforce
                // the captured deadline too, before granting execution rights.
                if (System.nanoTime() >= task.queueDeadlineNanos) {
                    task.state = DataRequestTask.State.CANCELLED;
                    task.guard().cancelBeforeStart();
                    task.bodyReservation().release();
                    metrics.queueTimedOut();
                    task.dispatchFailure = queueTimeout();
                    submissionFailures.add(task);
                    addReady(source);
                    startedAny = true; // Keep scanning remaining eligible tasks.
                    continue;
                }
                if (!startTaskLocked(task, source)) {
                    submissionFailures.add(task);
                } else {
                    startedAny = true;
                }
                addReady(source);
            }
            if (!startedAny) {
                break;
            }
        }
    }

    private boolean startTaskLocked(DataRequestTask task, SourceState source) {
        task.state = DataRequestTask.State.RUNNING;
        task.startedNanos = System.nanoTime();
        source.active++;
        globalActive++;
        running.add(task);
        try {
            execute(() -> runTask(task));
        } catch (RuntimeException ex) {
            source.active--;
            globalActive--;
            running.remove(task);
            task.state = DataRequestTask.State.CANCELLED;
            task.guard().cancelBeforeStart();
            task.bodyReservation().release();
            log.warn(
                "Data worker submission rejected, traceId={}, sourceId={}",
                task.traceId(),
                task.dataSourceId(),
                ex);
            return false;
        }
        metrics.executionStarted(source.id);
        return true;
    }

    private void runTask(DataRequestTask task) {
        long budgetNanos = settings.executionBudgetNanos();
        DataExecutionControl control = new DataExecutionControl(
            task.dataSourceId(),
            task.traceId(),
            System.nanoTime() + budgetNanos,
            task.completion(),
            cancellationExecutor,
            metrics);
        task.executionControlSlot().set(control);
        ScheduledFuture<?> budgetFuture = null;
        try {
            budgetFuture = timer.schedule(control::timeout, budgetNanos, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException ex) {
            log.warn(
                "Execution budget timer rejected, traceId={}, sourceId={}",
                task.traceId(),
                task.dataSourceId(),
                ex);
        }
        DataExecutionControl.setCurrent(control);
        try {
            task.guard().run();
        } catch (RuntimeException ex) {
            log.error(
                "Unhandled data worker failure, traceId={}, sourceId={}",
                task.traceId(),
                task.dataSourceId(),
                ex);
            task.completion().error(new ApiException(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "服务器内部错误"));
        } finally {
            if (budgetFuture != null) {
                budgetFuture.cancel(false);
            }
            DataExecutionControl.clearCurrent();
            control.finish();
            finishTask(task);
        }
    }

    private void finishTask(DataRequestTask task) {
        List<DataRequestTask> submissionFailures = new ArrayList<>();
        lock.lock();
        try {
            if (task.state == DataRequestTask.State.DONE) {
                return;
            }
            task.state = DataRequestTask.State.DONE;
            running.remove(task);
            SourceState source = sources.get(task.dataSourceId());
            if (source != null && source.active > 0) {
                source.active--;
            }
            if (globalActive > 0) {
                globalActive--;
            }
            long queueWaitNanos = Math.max(0L, task.startedNanos - task.enqueuedNanos);
            long executionNanos = Math.max(0L, System.nanoTime() - task.startedNanos);
            metrics.executionFinished(task.dataSourceId(), queueWaitNanos, executionNanos);
            task.bodyReservation().release();
            taskFinished.signalAll();
            dispatchLocked(submissionFailures);
        } finally {
            lock.unlock();
        }
        completeSubmissionFailures(submissionFailures);
    }

    private void removeQueuedLocked(SourceState source, DataRequestTask task) {
        if (source.queue.remove(task)) {
            queueCount--;
            queuedBytes -= task.body().length;
            metrics.queueDequeued(task.body().length);
        }
        if (source.queue.isEmpty() && source.inReady) {
            readySources.remove(source.id);
            source.inReady = false;
        }
    }

    private void cancelQueuedForSourceLocked(
        SourceState source,
        List<DataRequestTask> cancelled,
        boolean shutdown
    ) {
        if (source.queue.isEmpty()) {
            return;
        }
        while (!source.queue.isEmpty()) {
            DataRequestTask task = source.queue.pollFirst();
            task.state = DataRequestTask.State.CANCELLED;
            cancelTimeoutFuture(task);
            task.guard().cancelBeforeStart();
            task.bodyReservation().release();
            queueCount--;
            queuedBytes -= task.body().length;
            metrics.queueDequeued(task.body().length);
            if (shutdown) {
                metrics.queueCancelledByShutdown();
            } else {
                metrics.queueCancelledBySource();
            }
            cancelled.add(task);
        }
        if (source.inReady) {
            readySources.remove(source.id);
            source.inReady = false;
        }
    }

    private void addReady(SourceState source) {
        if (!source.inReady && source.enabled && !source.queue.isEmpty()) {
            readySources.addLast(source.id);
            source.inReady = true;
        }
    }

    private SourceState resolveSource(long dataSourceId) {
        SourceState existing = sources.get(dataSourceId);
        if (existing != null) {
            return existing;
        }
        DataSourceRecord record = dataSourceRepository.findById(dataSourceId).orElse(null);
        if (record == null) {
            return null;
        }
        SourceState created = new SourceState(
            dataSourceId,
            clampSourceLimit(record.maxConcurrency(), record.poolMax()),
            record.enabled());
        SourceState raced = sources.putIfAbsent(dataSourceId, created);
        return raced == null ? created : raced;
    }

    private void cancelTimeoutFuture(DataRequestTask task) {
        ScheduledFuture<?> future = task.queueTimeoutFuture;
        if (future != null) {
            future.cancel(false);
            task.queueTimeoutFuture = null;
        }
    }

    private void completeSubmissionFailures(List<DataRequestTask> failures) {
        for (DataRequestTask task : failures) {
            log.warn(
                "Data task could not be submitted to worker, traceId={}, sourceId={}",
                task.traceId(),
                task.dataSourceId());
            task.completion().error(task.dispatchFailure == null ? serviceUnavailable() : task.dispatchFailure);
        }
    }

    private void completeWithError(List<DataRequestTask> tasks, ApiException exception) {
        for (DataRequestTask task : tasks) {
            task.completion().error(exception);
        }
    }

    private void logQueuedCancellations(List<DataRequestTask> tasks, String reason) {
        for (DataRequestTask task : tasks) {
            log.warn(
                "Queued data task canceled, traceId={}, sourceId={}, reason={}",
                task.traceId(),
                task.dataSourceId(),
                reason);
        }
    }

    private void reject(DataRequestTask task, String reason) {
        log.warn(
            "Data request rejected, traceId={}, sourceId={}, reason={}",
            task.traceId(),
            task.dataSourceId(),
            reason);
    }

    private ApiException serviceDraining(String message) {
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_DRAINING",
            message,
            null,
            null,
            settings.retryAfterSeconds(),
            null);
    }

    private ApiException datasourceUnavailable() {
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "DATASOURCE_UNAVAILABLE",
            "目标数据源不可用",
            null,
            null,
            settings.retryAfterSeconds(),
            null);
    }

    private ApiException queueFull() {
        return new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "DATA_QUEUE_FULL",
            "数据执行队列已满，请稍后重试",
            null,
            null,
            settings.retryAfterSeconds(),
            null);
    }

    private ApiException queueMemory() {
        return new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "DATA_QUEUE_MEMORY_LIMIT",
            "排队请求体内存预算不足，请稍后重试",
            null,
            null,
            settings.retryAfterSeconds(),
            null);
    }

    private ApiException queueTimeout() {
        return new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "DATA_QUEUE_TIMEOUT",
            "排队等待超时，请稍后重试",
            null,
            null,
            settings.retryAfterSeconds(),
            null);
    }

    private ApiException serviceUnavailable() {
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_UNAVAILABLE",
            "数据执行暂不可用，请稍后重试",
            null,
            null,
            settings.retryAfterSeconds(),
            null);
    }

    private static int clampSourceLimit(int requested, int poolMax) {
        return Math.max(1, Math.min(100, Math.min(requested, Math.max(1, poolMax))));
    }

    private static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    private static final class SourceState {
        private final long id;
        private int limit;
        private boolean enabled;
        private boolean inReady;
        private int active;
        private final ArrayDeque<DataRequestTask> queue = new ArrayDeque<>();

        private SourceState(long id, int limit, boolean enabled) {
            this.id = id;
            this.limit = limit;
            this.enabled = enabled;
        }
    }
}
