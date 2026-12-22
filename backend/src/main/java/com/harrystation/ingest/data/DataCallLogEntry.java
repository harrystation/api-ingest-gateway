package com.harrystation.ingest.data;

public record DataCallLogEntry(
    String traceId,
    String requestId,
    Long tokenId,
    Long dataSourceId,
    String inputPluginCode,
    String tableName,
    String operation,
    String status,
    Integer inputRows,
    Integer returnedRows,
    Integer affectedRows,
    Boolean affectedRowsReliable,
    Boolean transactional,
    Long queueWaitMs,
    Long executionMs,
    Long durationMs,
    String sqlState,
    Integer vendorCode,
    String errorCode,
    String safeErrorMessage
) {
}
