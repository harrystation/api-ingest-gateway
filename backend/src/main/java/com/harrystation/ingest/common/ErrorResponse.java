package com.harrystation.ingest.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(
    String code,
    String message,
    String traceId,
    String requestId,
    String sqlState,
    Integer vendorCode,
    Map<String, Object> details
) {
    public ErrorResponse(String code, String message, String traceId) {
        this(code, message, traceId, null, null, null, null);
    }
}
