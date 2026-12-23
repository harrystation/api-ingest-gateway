package com.harrystation.ingest.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String REQUEST_ID_ATTRIBUTE = "requestId";

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorResponse> handleApi(
        ApiException ex,
        HttpServletRequest request,
        HttpServletResponse response
    ) {
        if (ex.getRetryAfterSeconds() != null) {
            response.setHeader("Retry-After", ex.getRetryAfterSeconds().toString());
        }
        if (isDataPlaneRejection(ex.getStatus())) {
            log.warn(
                "Request rejected, traceId={}, status={}, code={}",
                traceId(request),
                ex.getStatus().value(),
                ex.getCode());
        }
        return ResponseEntity.status(ex.getStatus())
            .body(new ErrorResponse(
                ex.getCode(),
                ex.getMessage(),
                traceId(request),
                requestId(request),
                ex.getSqlState(),
                ex.getVendorCode(),
                ex.getDetails()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(
        MethodArgumentNotValidException ex,
        HttpServletRequest request
    ) {
        FieldError fieldError = ex.getBindingResult().getFieldError();
        String message = fieldError == null ? "参数不合法" : fieldError.getDefaultMessage();
        return ResponseEntity.badRequest()
            .body(error("VALIDATION_ERROR", message, request));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleBadJson(
        HttpMessageNotReadableException ex,
        HttpServletRequest request
    ) {
        return ResponseEntity.badRequest()
            .body(error("VALIDATION_ERROR", "请求体不是合法的 JSON", request));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<ErrorResponse> handleDuplicate(
        DuplicateKeyException ex,
        HttpServletRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(error("ALREADY_EXISTS", "名称或记录已存在", request));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleIntegrity(
        DataIntegrityViolationException ex,
        HttpServletRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
            .body(error("ALREADY_EXISTS", "数据约束校验失败或记录仍被引用", request));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleOther(Exception ex, HttpServletRequest request) {
        if (ex instanceof org.springframework.beans.TypeMismatchException) {
            return ResponseEntity.badRequest().body(error("VALIDATION_ERROR", "参数类型不合法", request));
        }
        if (ex instanceof org.springframework.web.ErrorResponse framework) {
            int status = framework.getStatusCode().value();
            String code = switch (status) {
                case 400 -> "VALIDATION_ERROR";
                case 404 -> "NOT_FOUND";
                case 405 -> "METHOD_NOT_ALLOWED";
                case 406 -> "NOT_ACCEPTABLE";
                case 413 -> "PAYLOAD_TOO_LARGE";
                case 415 -> "UNSUPPORTED_MEDIA_TYPE";
                default -> status >= 500 ? "INTERNAL_ERROR" : "REQUEST_REJECTED";
            };
            String message = switch (status) {
                case 400 -> "请求参数不合法";
                case 404 -> "接口或资源不存在";
                case 405 -> "不支持此请求方法";
                case 406 -> "无法提供请求的响应类型";
                case 413 -> "请求体过大";
                case 415 -> "不支持的 Content-Type";
                default -> status >= 500 ? "服务器内部错误" : "请求无法处理";
            };
            if (status >= 500) { log.error("Framework error, traceId={}", traceId(request), ex); }
            return ResponseEntity.status(status).headers(framework.getHeaders()).body(error(code, message, request));
        }
        log.error("Unhandled error, traceId={}", traceId(request), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
            .body(error("INTERNAL_ERROR", "服务器内部错误", request));
    }

    private static boolean isDataPlaneRejection(HttpStatus status) {
        return status == HttpStatus.PAYLOAD_TOO_LARGE
            || status == HttpStatus.TOO_MANY_REQUESTS
            || status == HttpStatus.SERVICE_UNAVAILABLE
            || status == HttpStatus.GATEWAY_TIMEOUT;
    }

    private static ErrorResponse error(String code, String message, HttpServletRequest request) {
        return new ErrorResponse(code, message, traceId(request), requestId(request), null, null, null);
    }

    private static String traceId(HttpServletRequest request) {
        Object value = request.getAttribute(TraceIdFilter.TRACE_ID_ATTRIBUTE);
        return value == null ? null : value.toString();
    }

    private static String requestId(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ID_ATTRIBUTE);
        return value == null ? null : value.toString();
    }
}
