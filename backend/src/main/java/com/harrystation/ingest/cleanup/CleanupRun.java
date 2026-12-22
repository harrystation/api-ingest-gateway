package com.harrystation.ingest.cleanup;

import java.time.Instant;

public record CleanupRun(
    Long id,
    String taskCode,
    Instant startedAt,
    Instant finishedAt,
    Long deletedRows,
    String status,
    String safeErrorMessage
) {
}
