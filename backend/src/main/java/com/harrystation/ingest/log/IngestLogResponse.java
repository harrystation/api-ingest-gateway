package com.harrystation.ingest.log;

import java.time.Instant;

public record IngestLogResponse(
    Long id,
    Long apiKeyId,
    Long dataSourceId,
    String tableName,
    String requestId,
    Integer rowCount,
    Integer affectedRows,
    String status,
    String errorMessage,
    Long durationMs,
    Instant createdAt
) {
}
