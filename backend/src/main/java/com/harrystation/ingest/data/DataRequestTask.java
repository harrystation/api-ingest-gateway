package com.harrystation.ingest.data;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A data-plane task after intake. The scheduler owns its queue/permit
 * lifecycle; the QA/HTTP layer owns the response completion. No target JDBC
 * connection is acquired by this object until a worker actually starts.
 */
public final class DataRequestTask {

    enum State {
        QUEUED,
        RUNNING,
        DONE,
        CANCELLED
    }

    private final long dataSourceId;
    private final byte[] body;
    private final DataBodyReservation bodyReservation;
    private final String traceId;
    private final DataTaskCompletion completion;
    private final QueuedRequestGuard guard;
    private final AtomicReference<DataExecutionControl> executionControl = new AtomicReference<>();

    volatile com.harrystation.ingest.common.ApiException dispatchFailure;
    volatile State state = State.QUEUED;
    volatile long enqueuedNanos;
    volatile long queueDeadlineNanos;
    volatile long startedNanos;
    volatile ScheduledFuture<?> queueTimeoutFuture;

    public DataRequestTask(
        long dataSourceId,
        byte[] body,
        DataBodyReservation bodyReservation,
        String traceId,
        DataTaskCompletion completion,
        QueuedRequestGuard guard
    ) {
        this.dataSourceId = dataSourceId;
        this.body = body;
        this.bodyReservation = bodyReservation;
        this.traceId = traceId;
        this.completion = completion;
        this.guard = guard;
    }

    public long dataSourceId() {
        return dataSourceId;
    }

    public byte[] body() {
        return body;
    }

    public DataBodyReservation bodyReservation() {
        return bodyReservation;
    }

    public String traceId() {
        return traceId;
    }

    public DataTaskCompletion completion() {
        return completion;
    }

    QueuedRequestGuard guard() {
        return guard;
    }

    AtomicReference<DataExecutionControl> executionControlSlot() {
        return executionControl;
    }

    public DataExecutionControl executionControl() {
        return executionControl.get();
    }
}
