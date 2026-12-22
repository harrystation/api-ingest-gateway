package com.harrystation.ingest.ingest;

import com.harrystation.ingest.apikey.ApiKeyRecord;
import com.harrystation.ingest.apikey.ApiKeyService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TraceIdFilter;
import com.harrystation.ingest.data.DataBodyBudget;
import com.harrystation.ingest.data.DataBodyReservation;
import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.DataIntakeAdmission;
import com.harrystation.ingest.data.DataIntakeReader;
import com.harrystation.ingest.data.DataRequestTask;
import com.harrystation.ingest.data.DataTaskCompletion;
import com.harrystation.ingest.data.QueuedRequestGuard;
import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Function;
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
    private final DataIntakeAdmission intakeAdmission;
    private final DataBodyBudget bodyBudget;
    private final DataIntakeReader intakeReader;
    private final DataExecutionPool executionPool;

    public IngestController(
        ApiKeyService apiKeyService,
        IngestService ingestService,
        DataIntakeAdmission intakeAdmission,
        DataBodyBudget bodyBudget,
        DataIntakeReader intakeReader,
        DataExecutionPool executionPool
    ) {
        this.apiKeyService = apiKeyService;
        this.ingestService = ingestService;
        this.intakeAdmission = intakeAdmission;
        this.bodyBudget = bodyBudget;
        this.intakeReader = intakeReader;
        this.executionPool = executionPool;
    }

    @PostMapping("/api/insert")
    public DeferredResult<ResponseEntity<Object>> insert(
        @RequestHeader(value = "X-API-Key", required = false) String apiKeyHeader,
        HttpServletRequest request
    ) {
        executionPool.ensureAdmissionOpen();
        requireJsonContentType(request.getContentType());
        ApiKeyRecord apiKey = apiKeyService.authenticate(apiKeyHeader);

        DataIntakeAdmission.Permit permit = intakeAdmission.acquire();
        DataBodyReservation reservation = null;
        boolean handedOff = false;
        try {
            reservation = bodyBudget.beginIntake();
            byte[] body = intakeReader.read(request, reservation);
            permit.close();

            String traceId = (String) request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
            DeferredResult<ResponseEntity<Object>> deferred =
                new DeferredResult<>(executionPool.asyncTimeoutMillis());
            Function<ApiException, ResponseEntity<Object>> errorMapper = IngestController::errorResponse;
            DataTaskCompletion completion = new DataTaskCompletion(deferred, errorMapper);
            QueuedRequestGuard guard = new QueuedRequestGuard(deferred, () -> {
                MDC.put("traceId", traceId);
                try {
                    InsertResponse response = ingestService.process(
                        apiKey.id(),
                        apiKey.dataSourceId(),
                        body);
                    completion.success(ResponseEntity.ok(response));
                } catch (ApiException ex) {
                    completion.error(ex);
                } catch (Exception ex) {
                    log.error("Legacy insert task failed, traceId={}", traceId, ex);
                    completion.error(new ApiException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "INTERNAL_ERROR",
                        "服务器内部错误"));
                } finally {
                    MDC.remove("traceId");
                }
            });
            DataRequestTask task = new DataRequestTask(
                apiKey.dataSourceId(),
                body,
                reservation,
                traceId,
                completion,
                guard);

            deferred.onTimeout(() -> {
                executionPool.cancel(task);
                completion.error(new ApiException(
                    HttpStatus.GATEWAY_TIMEOUT,
                    "TARGET_TIMEOUT",
                    "请求超时；已开始的执行结果需核实，禁止盲目重试"));
            });
            deferred.onError(error -> {
                if (!completion.isCompleted()) {
                    executionPool.cancel(task);
                }
            });
            deferred.onCompletion(() -> {
                if (!completion.isCompleted()) {
                    executionPool.cancel(task);
                }
            });
            executionPool.submit(task);
            handedOff = true;
            return deferred;
        } finally {
            permit.close();
            if (!handedOff && reservation != null) {
                reservation.release();
            }
        }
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
        int status = "TARGET_CONSTRAINT_VIOLATION".equals(exception.getCode())
            ? 400 : exception.getStatus().value();
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (exception.getRetryAfterSeconds() != null) {
            builder.header(HttpHeaders.RETRY_AFTER, exception.getRetryAfterSeconds().toString());
        }
        return builder.body(new LegacyIngestExceptionHandler.LegacyErrorResponse(
            status,
            exception.getMessage()));
    }
}
