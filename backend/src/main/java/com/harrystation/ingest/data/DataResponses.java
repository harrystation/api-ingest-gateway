package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.ErrorResponse;
import com.harrystation.ingest.data.dto.ApiDataResponse;
import com.harrystation.ingest.data.dto.OperationResults;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

public final class DataResponses {

    private DataResponses() {
    }

    public static ResponseEntity<Object> success(
        String traceId,
        String requestId,
        OperationResults.OperationResult data
    ) {
        return ResponseEntity.ok(new ApiDataResponse<>("OK", "ok", traceId, requestId, data));
    }

    public static ResponseEntity<Object> successTableInfo(
        String traceId,
        String requestId,
        TableInfoResult data
    ) {
        return ResponseEntity.ok(new ApiDataResponse<>("OK", "ok", traceId, requestId, data));
    }

    public static ResponseEntity<Object> error(ApiException exception, String traceId, String requestId) {
        HttpHeaders headers = new HttpHeaders();
        if (exception.getRetryAfterSeconds() != null) {
            headers.set(HttpHeaders.RETRY_AFTER, exception.getRetryAfterSeconds().toString());
        }
        ErrorResponse body = new ErrorResponse(
            exception.getCode(),
            exception.getMessage(),
            traceId,
            requestId,
            exception.getSqlState(),
            exception.getVendorCode(),
            exception.getDetails());
        return ResponseEntity.status(exception.getStatus()).headers(headers).body(body);
    }

    public static ResponseEntity<Object> internal(String traceId, String requestId) {
        return error(
            new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "服务器内部错误"),
            traceId,
            requestId);
    }
}
