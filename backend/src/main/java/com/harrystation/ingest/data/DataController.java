package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TraceIdFilter;
import com.harrystation.ingest.data.dto.OperationResults;
import com.harrystation.ingest.token.ApiTokenAuthenticator;
import com.harrystation.ingest.token.AuthenticatedApiToken;
import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

@RestController
public class DataController {

    private static final Logger log = LoggerFactory.getLogger(DataController.class);

    private final ApiTokenAuthenticator tokenAuthenticator;
    private final DataIntakeReader intakeReader;
    private final DataExecutionPool executionPool;
    private final DataProcessingService processingService;

    public DataController(
        ApiTokenAuthenticator tokenAuthenticator,
        DataIntakeReader intakeReader,
        DataExecutionPool executionPool,
        DataProcessingService processingService
    ) {
        this.tokenAuthenticator = tokenAuthenticator;
        this.intakeReader = intakeReader;
        this.executionPool = executionPool;
        this.processingService = processingService;
    }

    @PostMapping("/api/v1/data")
    public DeferredResult<ResponseEntity<Object>> insert(HttpServletRequest request) {
        String rawToken = bearerToken(request.getHeader("Authorization"));
        if (rawToken == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "缺少机器 Token");
        }
        AuthenticatedApiToken token = tokenAuthenticator.authenticate(rawToken);
        requireSupportedContentType(request.getContentType(), token);
        byte[] body = intakeReader.read(request);
        String traceId = (String) request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
        long enqueuedNanos = System.nanoTime();
        DataTaskContext context = new DataTaskContext(
            token.record().id(),
            token.dataSourceId(),
            token.inputPluginCode(),
            body,
            traceId,
            enqueuedNanos);
        AtomicReference<String> requestIdRef = new AtomicReference<>();
        DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>(executionPool.asyncTimeoutMillis());
        QueuedRequestGuard task = new QueuedRequestGuard(deferred, () -> {
                MDC.put("traceId", traceId);
                try {
                    OperationResults.OperationResult data = processingService.process(context, requestIdRef);
                    deferred.setResult(DataResponses.success(traceId, requestIdRef.get(), data));
                } catch (ApiException ex) {
                    deferred.setResult(DataResponses.error(ex, traceId, requestIdRef.get()));
                } catch (Exception ex) {
                    log.error("Unhandled data task error, traceId={}", traceId, ex);
                    deferred.setResult(DataResponses.internal(traceId, requestIdRef.get()));
                } finally {
                    MDC.remove("traceId");
                }
            });
        Runnable cancelQueued = () -> {
            if (task.cancelBeforeStart()) executionPool.remove(task);
        };
        deferred.onTimeout(() -> {
            cancelQueued.run();
            deferred.setResult(DataResponses.error(new ApiException(HttpStatus.GATEWAY_TIMEOUT,
                "TARGET_TIMEOUT", "请求超时；已开始的执行结果需核实，禁止盲目重试"), traceId, requestIdRef.get()));
        });
        deferred.onError(error -> cancelQueued.run());
        deferred.onCompletion(cancelQueued);
        try {
            executionPool.execute(task);
        } catch (RejectedExecutionException ex) {
            throw queueFull();
        }
        return deferred;
    }

    private static String bearerToken(String authorization) {
        if (authorization == null) {
            return null;
        }
        String value = authorization.trim();
        if (value.length() <= 7 || !value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = value.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private static void requireSupportedContentType(String contentType, AuthenticatedApiToken token) {
        if (contentType == null || contentType.isBlank()) {
            throw unsupportedMediaType();
        }
        MediaType requested;
        try {
            requested = MediaType.parseMediaType(contentType);
        } catch (InvalidMediaTypeException ex) {
            throw unsupportedMediaType();
        }
        for (String supported : token.plugin().contentTypes()) {
            try {
                MediaType accepted = MediaType.parseMediaType(supported);
                if (accepted.getType().equalsIgnoreCase(requested.getType())
                    && accepted.getSubtype().equalsIgnoreCase(requested.getSubtype())) {
                    return;
                }
            } catch (InvalidMediaTypeException ignored) {
                // An invalid descriptor entry cannot match a client request.
            }
        }
        throw unsupportedMediaType();
    }

    private ApiException queueFull() {
        return new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "DATA_QUEUE_FULL",
            "数据执行队列已满，请稍后重试",
            null,
            null,
            executionPool.retryAfterSeconds(),
            null);
    }

    private static ApiException unsupportedMediaType() {
        return new ApiException(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "UNSUPPORTED_MEDIA_TYPE",
            "Content-Type 与输入插件不匹配");
    }
}
