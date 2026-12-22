package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Owns the raw request-body byte accounting. A reservation starts in the
 * intake budget and is transferred atomically to the retained budget when the
 * request is admitted. Retained means queued or executing: raw bodies remain
 * charged until the worker releases them, so there is no unaccounted handoff.
 */
@Component
public class DataBodyBudget {

    private final DataSchedulingSettings settings;
    private final DataPlaneMetrics metrics;
    private final long intakeLimitBytes;
    private final long retainedLimitBytes;
    private long intakeBytes;
    private long retainedBytes;

    @Autowired
    public DataBodyBudget(DataSchedulingSettings settings, DataPlaneMetrics metrics) {
        this(settings, metrics, settings.intakeMemoryBytes(), settings.queueMemoryBytes());
    }

    DataBodyBudget(
        DataSchedulingSettings settings,
        DataPlaneMetrics metrics,
        long intakeLimitBytes,
        long retainedLimitBytes
    ) {
        this.settings = settings;
        this.metrics = metrics;
        this.intakeLimitBytes = Math.max(0L, intakeLimitBytes);
        this.retainedLimitBytes = Math.max(0L, retainedLimitBytes);
    }

    public DataBodyReservation beginIntake() {
        return new DataBodyReservation(this);
    }

    synchronized void reserveIntake(DataBodyReservation reservation, long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("byte count must not be negative");
        }
        if (intakeBytes + bytes > intakeLimitBytes) {
            metrics.intakeMemoryLimited();
            throw new ApiException(
                HttpStatus.TOO_MANY_REQUESTS,
                "DATA_INTAKE_MEMORY_LIMIT",
                "数据接收内存预算不足，请稍后重试",
                null,
                null,
                settings.retryAfterSeconds(),
                null);
        }
        intakeBytes += bytes;
    }

    synchronized boolean transferIntakeToRetained(DataBodyReservation reservation, long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("byte count must not be negative");
        }
        if (retainedBytes + bytes > retainedLimitBytes) {
            return false;
        }
        if (intakeBytes < bytes) {
            throw new IllegalStateException("intake reservation accounting mismatch");
        }
        intakeBytes -= bytes;
        retainedBytes += bytes;
        return true;
    }

    synchronized void release(DataBodyReservation.Stage stage, long bytes) {
        if (stage == DataBodyReservation.Stage.INTAKE) {
            intakeBytes = Math.max(0L, intakeBytes - bytes);
        } else if (stage == DataBodyReservation.Stage.RETAINED) {
            retainedBytes = Math.max(0L, retainedBytes - bytes);
        }
    }

    public synchronized long intakeBytes() {
        return intakeBytes;
    }

    public synchronized long retainedBytes() {
        return retainedBytes;
    }

    public long intakeLimitBytes() {
        return intakeLimitBytes;
    }

    public long retainedLimitBytes() {
        return retainedLimitBytes;
    }
}
