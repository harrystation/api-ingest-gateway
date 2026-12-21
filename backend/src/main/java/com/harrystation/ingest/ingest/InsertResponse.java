package com.harrystation.ingest.ingest;

public record InsertResponse(
    int code,
    String message,
    String requestId,
    String table,
    int rows,
    int affected
) {
}
