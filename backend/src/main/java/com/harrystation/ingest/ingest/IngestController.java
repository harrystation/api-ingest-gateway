package com.harrystation.ingest.ingest;

import com.harrystation.ingest.apikey.ApiKeyRecord;
import com.harrystation.ingest.apikey.ApiKeyService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TraceIdFilter;
import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.DataIntakeReader;
import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

@RestController
public class IngestController {

    private static final Logger log = LoggerFactory.getLogger(IngestController.class);

    private final ApiKeyService apiKeyService;
    private final IngestService ingestService;
    private final DataIntakeReader intakeReader;
    private final DataExecutionPool executionPool;

    public IngestController(
        ApiKeyService apiKeyService,
        IngestService ingestService,
        DataIntakeReader intakeReader,
        DataExecutionPool executionPool
    ) {
        this.apiKeyService = apiKeyService;
        this.ingestService = ingestService;
        this.intakeReader = intakeReader;
        this.executionPool = executionPool;
    }

    @PostMapping("/api/insert")
    public DeferredResult<ResponseEntity<Object>> insert(
        @RequestHeader(value = "X-API-Key", required = false) String apiKeyHeader,
        HttpServletRequest request
    ) {
        requireJsonContentType(request.getContentType());
        ApiKeyRecord apiKey = apiKeyService.authenticate(apiKeyHeader);
        byte[] body = intakeReader.read(request);
        String traceId = (String) request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
        DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>();
        try {
            executionPool.execute(() -> {
                MDC.put("traceId", traceId);
                try {
                    InsertResponse response = ingestService.process(apiKey.id(), apiKey.dataSourceId(), body);
                    deferred.setResult(ResponseEntity.ok(response));
                } catch (ApiException ex) {
                    deferred.setResult(errorResponse(ex));
                } catch (Exception ex) {
                    log.error("Legacy insert task failed, traceId={}", traceId, ex);
                    deferred.setResult(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(new LegacyIngestExceptionHandler.LegacyErrorResponse(500, "服务器内部错误")));
                } finally {
                    MDC.remove("traceId");
                }
            });
        } catch (RejectedExecutionException ex) {
            throw queueFull();
        }
        return deferred;
    }

    private static void requireJsonContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            throw unsupportedMediaType();
        }
        try {
            MediaType mediaType = MediaType.parseMediaType(contentType);
            boolean json = "application".equalsIgnoreCase(mediaType.getType())
                && ("json".equalsIgnoreCase(mediaType.getSubtype())
                    || mediaType.getSubtype().toLowerCase().endsWith("+json"));
            if (!json) {
                throw unsupportedMediaType();
            }
        } catch (InvalidMediaTypeException ex) {
            throw unsupportedMediaType();
        }
    }

    private static ApiException unsupportedMediaType() {
        return new ApiException(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "UNSUPPORTED_MEDIA_TYPE",
            "Content-Type 必须是 JSON");
    }

    private static ResponseEntity<Object> errorResponse(ApiException exception) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(exception.getStatus());
        if (exception.getRetryAfterSeconds() != null) {
            builder.header(HttpHeaders.RETRY_AFTER, exception.getRetryAfterSeconds().toString());
        }
        return builder.body(new LegacyIngestExceptionHandler.LegacyErrorResponse(
            exception.getStatus().value(),
            exception.getMessage()));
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
}
