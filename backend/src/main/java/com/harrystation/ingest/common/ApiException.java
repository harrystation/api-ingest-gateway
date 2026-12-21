package com.harrystation.ingest.common;

import java.util.Map;
import org.springframework.http.HttpStatus;

public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final String sqlState;
    private final Integer vendorCode;
    private final Integer retryAfterSeconds;
    private final Map<String, Object> details;

    public ApiException(HttpStatus status, String message) {
        this(status, defaultCode(status), message, null, null, null, null);
    }

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null, null, null, null);
    }

    public ApiException(
        HttpStatus status,
        String code,
        String message,
        String sqlState,
        Integer vendorCode
    ) {
        this(status, code, message, sqlState, vendorCode, null, null);
    }

    public ApiException(
        HttpStatus status,
        String code,
        String message,
        String sqlState,
        Integer vendorCode,
        Integer retryAfterSeconds,
        Map<String, Object> details
    ) {
        super(message);
        this.status = status;
        this.code = code;
        this.sqlState = sqlState;
        this.vendorCode = vendorCode;
        this.retryAfterSeconds = retryAfterSeconds;
        this.details = details;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public String getSqlState() {
        return sqlState;
    }

    public Integer getVendorCode() {
        return vendorCode;
    }

    public Integer getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public static String defaultCode(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "VALIDATION_ERROR";
            case UNAUTHORIZED -> "UNAUTHENTICATED";
            case FORBIDDEN -> "FORBIDDEN";
            case NOT_FOUND -> "NOT_FOUND";
            case CONFLICT -> "CONFLICT";
            case PAYLOAD_TOO_LARGE -> "PAYLOAD_TOO_LARGE";
            case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
            case REQUEST_TIMEOUT -> "REQUEST_TIMEOUT";
            case TOO_MANY_REQUESTS -> "RATE_LIMITED";
            case UNPROCESSABLE_ENTITY -> "CAPABILITY_UNSUPPORTED";
            case BAD_GATEWAY -> "TARGET_SQL_ERROR";
            case SERVICE_UNAVAILABLE -> "SERVICE_UNAVAILABLE";
            case GATEWAY_TIMEOUT -> "TARGET_TIMEOUT";
            default -> "INTERNAL_ERROR";
        };
    }
}
