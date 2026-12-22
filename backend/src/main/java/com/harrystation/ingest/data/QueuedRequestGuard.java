package com.harrystation.ingest.data;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.web.context.request.async.DeferredResult;

/** Queued -> running OR cancelled. A terminal HTTP request cannot start SQL. */
public final class QueuedRequestGuard implements Runnable {
    private final AtomicInteger state = new AtomicInteger();
    private final DeferredResult<?> response;
    private final Runnable work;
    public QueuedRequestGuard(DeferredResult<?> response, Runnable work) {
        this.response = response;
        this.work = work;
    }
    public boolean cancelBeforeStart() { return state.compareAndSet(0, 2); }
    @Override public void run() {
        if (response.isSetOrExpired()) cancelBeforeStart();
        if (state.compareAndSet(0, 1)) work.run();
    }
}
