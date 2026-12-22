package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Non-blocking intake concurrency admission. The limit is read for every
 * request, so increasing or lowering intake concurrency never kills a body
 * read that already owns a permit.
 */
@Component
public class DataIntakeAdmission {

    private final DataSchedulingSettings settings;
    private final DataPlaneMetrics metrics;
    private final AtomicInteger active = new AtomicInteger();

    public DataIntakeAdmission(DataSchedulingSettings settings, DataPlaneMetrics metrics) {
        this.settings = settings;
        this.metrics = metrics;
    }

    public Permit acquire() {
        while (true) {
            int current = active.get();
            if (current >= settings.intakeMaxConcurrent()) {
                metrics.intakeBusy();
                throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "DATA_INTAKE_BUSY",
                    "数据接收并发已满，请稍后重试",
                    null,
                    null,
                    settings.retryAfterSeconds(),
                    null);
            }
            if (active.compareAndSet(current, current + 1)) {
                metrics.intakeStarted();
                return new Permit();
            }
        }
    }

    public int activeCount() {
        return active.get();
    }

    public final class Permit implements AutoCloseable {

        private final AtomicBoolean released = new AtomicBoolean();

        private Permit() {
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                active.decrementAndGet();
                metrics.intakeFinished();
            }
        }
    }
}
