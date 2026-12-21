package com.harrystation.ingest.apikey;

import java.time.Instant;

public record ApiKeyRecord(
    Long id,
    String name,
    Long dataSourceId,
    String keyHash,
    String keyPrefix,
    String allowedTables,
    boolean enabled,
    Instant createdAt,
    Instant updatedAt
) {
}
