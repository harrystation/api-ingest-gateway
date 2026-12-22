package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;

/**
 * Single terminal HTTP response for a data request. Scheduler rejections,
 * queue timeouts, execution-budget timeouts and worker outcomes race through
 * this gate, so at most one JSON response is emitted.
 */
public final class DataTaskCompletion {

    private final DeferredResult<ResponseEntity<Object>> deferred;
    private final Function<ApiException, ResponseEntity<Object>> errorMapper;
    private final AtomicBoolean completed = new AtomicBoolean();

    public DataTaskCompletion(
        DeferredResult<ResponseEntity<Object>> deferred,
        Function<ApiException, ResponseEntity<Object>> errorMapper
    ) {
        this.deferred = deferred;
        this.errorMapper = errorMapper;
    }

    public boolean success(ResponseEntity<Object> response) {
        return complete(response);
    }

    public boolean error(ApiException exception) {
        return complete(errorMapper.apply(exception));
    }

    public boolean isCompleted() {
        return completed.get();
    }

    public DeferredResult<ResponseEntity<Object>> deferred() {
        return deferred;
    }

    private boolean complete(ResponseEntity<Object> response) {
        if (!completed.compareAndSet(false, true)) {
            return false;
        }
        if (deferred.isSetOrExpired()) {
            return false;
        }
        return deferred.setResult(response);
    }
}
