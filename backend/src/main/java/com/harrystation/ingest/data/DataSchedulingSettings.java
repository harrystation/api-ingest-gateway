package com.harrystation.ingest.data;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Step 6 settings snapshot.
 *
 * <p>Restart-only limits are captured when the bean is created. Values marked
 * dynamic in the architecture are read per event so an administrator can
 * change them without restarting the process. The per-enqueue queue deadline
 * and per-start execution budget are snapshots: an update never changes an
 * already queued task.</p>
 */
@Component
public class DataSchedulingSettings {

    private static final int RESPONSE_HEADROOM_SECONDS = 5;

    private final SystemConfigService configService;
    private final int queueCapacity;
    private final long queueMemoryBytes;
    private final long intakeMemoryBytes;
    private final long asyncTimeoutMillis;
    private final Long shutdownDrainMillisOverride;

    @Autowired
    public DataSchedulingSettings(SystemConfigService configService) {
        this(
            configService,
            clamp(configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, 100), 0, 1000),
            mib(clamp(configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB, 64), 1, 1024)),
            mib(clamp(configService.getInt(ConfigKeys.DATA_INTAKE_MEMORY_MB, 64), 1, 1024)),
            secondsToMillis(clamp(configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 50), 1, 600)),
            null);
        validate();
    }

    /**
     * Constructor for deterministic tests with small capacities. Dynamic values
     * are still read from the supplied config service.
     */
    DataSchedulingSettings(
        SystemConfigService configService,
        int queueCapacity,
        long queueMemoryBytes,
        long intakeMemoryBytes,
        long asyncTimeoutMillis,
        Long shutdownDrainMillis
    ) {
        this.configService = configService;
        this.queueCapacity = clamp(queueCapacity, 0, 1000);
        this.queueMemoryBytes = clamp(queueMemoryBytes, 0, mib(1024));
        this.intakeMemoryBytes = clamp(intakeMemoryBytes, 0, mib(1024));
        this.asyncTimeoutMillis = clamp(asyncTimeoutMillis, 1, secondsToMillis(600));
        this.shutdownDrainMillisOverride = shutdownDrainMillis == null
            ? null
            : clamp(shutdownDrainMillis, 1, secondsToMillis(300));
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    public long queueMemoryBytes() {
        return queueMemoryBytes;
    }

    public long intakeMemoryBytes() {
        return intakeMemoryBytes;
    }

    public long asyncTimeoutMillis() {
        return asyncTimeoutMillis;
    }

    public long shutdownDrainMillis() {
        if (shutdownDrainMillisOverride != null) {
            return shutdownDrainMillisOverride;
        }
        return secondsToMillis(clamp(
            configService.getInt(ConfigKeys.DATA_SHUTDOWN_DRAIN_SECONDS, 30),
            1,
            300));
    }

    public int globalMaxConcurrency() {
        return clamp(configService.getInt(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, 10), 1, 100);
    }

    public int queueTimeoutSeconds() {
        return clamp(configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, 30), 1, 120);
    }

    public long queueTimeoutNanos() {
        return secondsToNanos(queueTimeoutSeconds());
    }

    public int executionBudgetSeconds() {
        int configured = clamp(
            configService.getInt(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, 15),
            1,
            120);
        int maxByHttp = Math.max(1, asyncTimeoutSeconds() - queueTimeoutSeconds() - RESPONSE_HEADROOM_SECONDS);
        return Math.min(configured, maxByHttp);
    }

    public long executionBudgetNanos() {
        return secondsToNanos(executionBudgetSeconds());
    }

    public int retryAfterSeconds() {
        return clamp(configService.getInt(ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, 1), 1, 60);
    }

    public int intakeMaxConcurrent() {
        return clamp(configService.getInt(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, 20), 1, 100);
    }

    public int statementTimeoutSeconds() {
        return clamp(configService.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10), 1, 300);
    }

    public int asyncTimeoutSeconds() {
        return (int) Math.max(1L, asyncTimeoutMillis / 1000L);
    }

    private void validate() {
        if (queueTimeoutSeconds() + executionBudgetSeconds() + RESPONSE_HEADROOM_SECONDS > asyncTimeoutSeconds()) {
            throw new IllegalStateException(
                "data execution budget cross-check failed: queue timeout + execution budget + response headroom exceeds server.async-timeout-seconds");
        }
        long maxBody = clamp(
            configService.getInt(ConfigKeys.DATA_MAX_JSON_BYTES, 5_242_880),
            1,
            5_242_880);
        if (queueMemoryBytes < maxBody || intakeMemoryBytes < maxBody) {
            throw new IllegalStateException(
                "data body budget cross-check failed: intake/queue memory must not be smaller than data.max-json-bytes");
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long clamp(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }

    private static long secondsToMillis(long value) {
        return value * 1000L;
    }

    private static long secondsToNanos(long value) {
        return value * 1_000_000_000L;
    }

    private static long mib(long value) {
        return value * 1024L * 1024L;
    }
}
