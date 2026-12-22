package com.harrystation.ingest.ingest;

import com.harrystation.ingest.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Keeps the legacy /api/insert error contract: {"code": 400, "message": "..."}.
 */
@RestControllerAdvice(assignableTypes = IngestController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LegacyIngestExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(LegacyIngestExceptionHandler.class);

    public record LegacyErrorResponse(int code, String message) {
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<LegacyErrorResponse> handleApi(
        ApiException ex,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        if (ex.getRetryAfterSeconds() != null) {
            response.setHeader(HttpHeaders.RETRY_AFTER, ex.getRetryAfterSeconds().toString());
        }
        if (isDataPlaneRejection(ex.getStatus())) {
            log.warn(
                "Legacy data request rejected, traceId={}, status={}, code={}",
                request.getAttribute("traceId"),
                ex.getStatus().value(),
                ex.getCode());
        }
        return ResponseEntity.status(ex.getStatus())
            .body(new LegacyErrorResponse(ex.getStatus().value(), ex.getMessage()));
    }

    private static boolean isDataPlaneRejection(HttpStatus status) {
        return status == HttpStatus.PAYLOAD_TOO_LARGE
            || status == HttpStatus.TOO_MANY_REQUESTS
            || status == HttpStatus.SERVICE_UNAVAILABLE
            || status == HttpStatus.GATEWAY_TIMEOUT;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<LegacyErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String message = fieldError == null ? "参数不合法" : fieldError.getDefaultMessage();
        return ResponseEntity.badRequest().body(new LegacyErrorResponse(400, message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<LegacyErrorResponse> handleBadJson(HttpMessageNotReadableException ex) {
        return ResponseEntity.badRequest().body(new LegacyErrorResponse(400, "请求体不是合法的 JSON"));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<LegacyErrorResponse> handleDuplicate(DuplicateKeyException ex) {
        return ResponseEntity.badRequest().body(new LegacyErrorResponse(400, "名称或记录已存在"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<LegacyErrorResponse> handleIntegrity(DataIntegrityViolationException ex) {
        return ResponseEntity.badRequest().body(new LegacyErrorResponse(400, "数据约束校验失败"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<LegacyErrorResponse> handleOther(Exception ex) {
        if (ex instanceof org.springframework.web.ErrorResponse errorResponse) {
            int status = errorResponse.getStatusCode().value();
            String message = status >= 500
                ? "服务器内部错误"
                : safeFrameworkMessage(errorResponse);
            if (status >= 500) {
                log.error("Legacy insert framework 5xx, status={}", status, ex);
            } else {
                log.warn("Legacy insert framework client error, status={}", status);
            }
            HttpHeaders headers = errorResponse.getHeaders();
            ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
            if (headers != null && !headers.isEmpty()) {
                builder.headers(headers);
            }
            return builder.body(new LegacyErrorResponse(status, message));
        }
        log.error("Legacy insert unhandled error", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(new LegacyErrorResponse(500, "服务器内部错误"));
    }

    private static String safeFrameworkMessage(org.springframework.web.ErrorResponse errorResponse) {
        if (errorResponse.getBody() != null && errorResponse.getBody().getDetail() != null
            && !errorResponse.getBody().getDetail().isBlank()) {
            return errorResponse.getBody().getDetail();
        }
        return "请求处理失败";
    }
}
