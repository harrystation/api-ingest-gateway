package com.harrystation.ingest.data;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Independent bounded data execution pool. Step 4 intentionally provides only
 * simple queue-capacity rejection; fairness, per-source limits, queue memory
 * budget, timeout cancellation and graceful drain are Step 6 work.
 */
@Component
public class DataExecutionPool {

    private final ThreadPoolExecutor executor;
    private long asyncTimeoutMillis = 50_000L;
    private final int retryAfterSeconds;
    private final int maxConcurrency;
    private final int queueCapacity;

    @Autowired
    public DataExecutionPool(SystemConfigService configService) {
        this(
            configService.getInt(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, 10),
            configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, 100),
            configService.getInt(ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, 1));
        asyncTimeoutMillis = Math.max(1, configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 50)) * 1000L;
    }

    DataExecutionPool(int maxConcurrency, int queueCapacity, int retryAfterSeconds) {
        this.maxConcurrency = Math.max(1, Math.min(maxConcurrency, 100));
        this.queueCapacity = Math.max(0, Math.min(queueCapacity, 1000));
        this.retryAfterSeconds = Math.max(1, Math.min(retryAfterSeconds, 60));
        BlockingQueue<Runnable> queue = this.queueCapacity == 0
            ? new SynchronousQueue<>()
            : new ArrayBlockingQueue<>(this.queueCapacity);
        AtomicInteger threadSequence = new AtomicInteger();
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "data-exec-" + threadSequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.executor = new ThreadPoolExecutor(
            this.maxConcurrency,
            this.maxConcurrency,
            60L,
            TimeUnit.SECONDS,
            queue,
            threadFactory,
            new ThreadPoolExecutor.AbortPolicy());
    }

    public void execute(Runnable task) {
        executor.execute(task);
    }

    public long asyncTimeoutMillis() { return asyncTimeoutMillis; }

    public void remove(Runnable task) { executor.remove(task); }

    public int retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public int activeCount() {
        return executor.getActiveCount();
    }

    public int queuedTaskCount() {
        return executor.getQueue().size();
    }

    public int maxConcurrency() {
        return maxConcurrency;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
