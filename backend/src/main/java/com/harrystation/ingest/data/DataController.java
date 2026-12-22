package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.TraceIdFilter;
import com.harrystation.ingest.data.dto.OperationResults;
import com.harrystation.ingest.token.ApiTokenAuthenticator;
import com.harrystation.ingest.token.AuthenticatedApiToken;
import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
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
    private final DataIntakeAdmission intakeAdmission;
    private final DataBodyBudget bodyBudget;
    private final DataIntakeReader intakeReader;
    private final DataExecutionPool executionPool;
    private final DataProcessingService processingService;

    public DataController(
        ApiTokenAuthenticator tokenAuthenticator,
        DataIntakeAdmission intakeAdmission,
        DataBodyBudget bodyBudget,
        DataIntakeReader intakeReader,
        DataExecutionPool executionPool,
        DataProcessingService processingService
    ) {
        this.tokenAuthenticator = tokenAuthenticator;
        this.intakeAdmission = intakeAdmission;
        this.bodyBudget = bodyBudget;
        this.intakeReader = intakeReader;
        this.executionPool = executionPool;
        this.processingService = processingService;
    }

    @PostMapping("/api/v1/data")
    public DeferredResult<ResponseEntity<Object>> insert(HttpServletRequest request) {
        executionPool.ensureAdmissionOpen();
        String rawToken = bearerToken(request.getHeader("Authorization"));
        if (rawToken == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "缺少机器 Token");
        }
        AuthenticatedApiToken token = tokenAuthenticator.authenticate(rawToken);
        requireSupportedContentType(request.getContentType(), token);

        DataIntakeAdmission.Permit permit = intakeAdmission.acquire();
        DataBodyReservation reservation = null;
        boolean handedOff = false;
        try {
            reservation = bodyBudget.beginIntake();
            byte[] body = intakeReader.read(request, reservation);
            permit.close();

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
            DeferredResult<ResponseEntity<Object>> deferred =
                new DeferredResult<>(executionPool.asyncTimeoutMillis());
            Function<ApiException, ResponseEntity<Object>> errorMapper =
                ex -> DataResponses.error(ex, traceId, requestIdRef.get());
            DataTaskCompletion completion = new DataTaskCompletion(deferred, errorMapper);
            QueuedRequestGuard guard = new QueuedRequestGuard(deferred, () -> {
                MDC.put("traceId", traceId);
                try {
                    OperationResults.OperationResult data = processingService.process(context, requestIdRef);
                    completion.success(DataResponses.success(traceId, requestIdRef.get(), data));
                } catch (ApiException ex) {
                    completion.error(ex);
                } catch (Exception ex) {
                    log.error("Unhandled data task error, traceId={}", traceId, ex);
                    completion.error(new ApiException(
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "INTERNAL_ERROR",
                        "服务器内部错误"));
                } finally {
                    MDC.remove("traceId");
                }
            });
            DataRequestTask task = new DataRequestTask(
                token.dataSourceId(),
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

    private static ApiException unsupportedMediaType() {
        return new ApiException(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE,
            "UNSUPPORTED_MEDIA_TYPE",
            "Content-Type 与输入插件不匹配");
    }
}
