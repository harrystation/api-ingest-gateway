package com.harrystation.ingest.data.dto;

public record ApiDataResponse<T>(
    String code,
    String message,
    String traceId,
    String requestId,
    T data
) {
}
