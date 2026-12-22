package com.harrystation.ingest.data;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.web.context.request.async.DeferredResult;
class QueuedRequestGuardTests {
    @Test void cancellationWinsBeforeStart() {
        var count = new AtomicInteger();
        var guard = new QueuedRequestGuard(new DeferredResult<>(), count::incrementAndGet);
        assertTrue(guard.cancelBeforeStart()); guard.run(); assertEquals(0, count.get());
    }
    @Test void completedResponseCannotStartWork() {
        var response = new DeferredResult<String>(); response.setResult("done");
        var count = new AtomicInteger(); new QueuedRequestGuard(response, count::incrementAndGet).run();
        assertEquals(0, count.get());
    }
    @Test void startedWorkIsNotMisreportedAsCancelledAndRunsOnce() {
        var count = new AtomicInteger();
        var guard = new QueuedRequestGuard(new DeferredResult<>(), count::incrementAndGet);
        guard.run(); assertFalse(guard.cancelBeforeStart()); guard.run(); assertEquals(1, count.get());
    }
}
