package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

/**
 * Per-execution deadline and best-effort cancellation handle.
 *
 * <p>Statement and connection references are registered by the worker's SQL
 * path. Statement cancellation runs on a separate bounded executor: scheduler
 * locks, timer threads and servlet threads never call blocking JDBC
 * cancel/abort. HTTP/execution-budget expiry cancels statements and waits for
 * the worker; only shutdown drain timeout additionally attempts best-effort
 * connection abort. A successful cancel/abort call is not a rollback
 * guarantee; the worker keeps its execution permit until it actually returns
 * and its cleanup runs.</p>
 */
public final class DataExecutionControl {

    private static final Logger log = LoggerFactory.getLogger(DataExecutionControl.class);
    private static final ThreadLocal<DataExecutionControl> CURRENT = new ThreadLocal<>();

    private final long sourceId;
    private final String traceId;
    private final long deadlineNanos;
    private final DataTaskCompletion completion;
    private final Executor cancellationExecutor;
    private final DataPlaneMetrics metrics;
    private final Set<Statement> statements = ConcurrentHashMap.newKeySet();
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicBoolean timedOut =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean cancelRequested =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean abortRequested =
        new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean finished =
        new java.util.concurrent.atomic.AtomicBoolean();

    DataExecutionControl(
        long sourceId,
        String traceId,
        long deadlineNanos,
        DataTaskCompletion completion,
        Executor cancellationExecutor,
        DataPlaneMetrics metrics
    ) {
        this.sourceId = sourceId;
        this.traceId = traceId;
        this.deadlineNanos = deadlineNanos;
        this.completion = completion;
        this.cancellationExecutor = cancellationExecutor;
        this.metrics = metrics;
    }

    public static DataExecutionControl current() {
        return CURRENT.get();
    }

    public static void ensureActiveIfCurrent() {
        DataExecutionControl control = CURRENT.get();
        if (control != null) {
            control.ensureActive();
        }
    }

    public static void registerStatementIfCurrent(Statement statement) {
        DataExecutionControl control = CURRENT.get();
        if (control != null) {
            control.registerStatement(statement);
        }
    }

    public static int effectiveStatementTimeoutSeconds(int configuredSeconds) {
        DataExecutionControl control = CURRENT.get();
        return control == null ? configuredSeconds : control.clampStatementTimeoutSeconds(configuredSeconds);
    }

    public static void registerConnectionIfCurrent(Connection connection) {
        DataExecutionControl control = CURRENT.get();
        if (control != null) {
            control.registerConnection(connection);
        }
    }

    static void setCurrent(DataExecutionControl control) {
        CURRENT.set(control);
    }

    static void clearCurrent() {
        CURRENT.remove();
    }

    public void registerStatement(Statement statement) {
        if (statement == null) {
            return;
        }
        statements.add(statement);
        if (cancelRequested.get()) {
            submitCancel(() -> cancelStatement(statement));
        }
    }

    public void registerConnection(Connection connection) {
        if (connection == null) {
            return;
        }
        connections.add(connection);
        if (abortRequested.get()) {
            submitCancel(() -> abortConnection(connection));
        }
    }

    public void ensureActive() {
        if (timedOut.get() || cancelRequested.get() || System.nanoTime() >= deadlineNanos) {
            throw targetTimeout();
        }
    }

    public boolean isTimedOut() {
        return timedOut.get();
    }

    public boolean isCancelRequested() {
        return cancelRequested.get();
    }

    public int clampStatementTimeoutSeconds(int configuredSeconds) {
        if (configuredSeconds <= 0) {
            return 0;
        }
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) {
            throw targetTimeout();
        }
        long remainingSeconds = Math.max(1L, (remainingNanos + 999_999_999L) / 1_000_000_000L);
        return (int) Math.max(1L, Math.min(configuredSeconds, remainingSeconds));
    }

    void timeout() {
        if (finished.get() || completion.isCompleted()) {
            return;
        }
        if (!timedOut.compareAndSet(false, true)) {
            return;
        }
        metrics.executionTimedOut();
        log.warn(
            "Data execution budget expired, traceId={}, sourceId={}",
            traceId,
            sourceId);
        completion.error(targetTimeout());
        requestCancel("execution_budget");
    }

    void cancelFromHttp(String reason) {
        if (finished.get()) {
            return;
        }
        requestCancel(reason);
    }

    void finish() {
        finished.set(true);
    }

    void requestCancel(String reason) {
        if (!cancelRequested.compareAndSet(false, true)) {
            return;
        }
        metrics.cancellationRequested();
        log.warn(
            "Data execution cancellation requested, traceId={}, sourceId={}, reason={}",
            traceId,
            sourceId,
            reason);
        submitCancel(() -> {
            for (Statement statement : statements) {
                cancelStatement(statement);
            }
        });
    }

    void abortAfterDrainTimeout(String reason) {
        if (finished.get()) {
            return;
        }
        requestCancel(reason);
        if (!abortRequested.compareAndSet(false, true)) {
            return;
        }
        log.warn(
            "Data execution connection abort requested, traceId={}, sourceId={}, reason={}",
            traceId,
            sourceId,
            reason);
        submitCancel(() -> {
            for (Connection connection : connections) {
                abortConnection(connection);
            }
        });
    }

    private void submitCancel(Runnable action) {
        try {
            cancellationExecutor.execute(action);
        } catch (RuntimeException ex) {
            log.debug(
                "Cancellation executor rejected work, traceId={}, sourceId={}",
                traceId,
                sourceId);
        }
    }

    private void cancelStatement(Statement statement) {
        try {
            statement.cancel();
        } catch (SQLException | RuntimeException ex) {
            log.debug(
                "Statement.cancel failed, traceId={}, sourceId={}",
                traceId,
                sourceId,
                ex);
        }
    }

    private void abortConnection(Connection connection) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException ex) {
            log.debug(
                "Connection.abort failed, traceId={}, sourceId={}",
                traceId,
                sourceId,
                ex);
        }
    }

    private static ApiException targetTimeout() {
        return new ApiException(
            HttpStatus.GATEWAY_TIMEOUT,
            "TARGET_TIMEOUT",
            "请求超时；已开始的执行结果需核实，禁止盲目重试");
    }
}
