package com.harrystation.ingest.grant;

import java.time.Instant;

public record DataSourceGrantRecord(
    long id,
    long userId,
    long dataSourceId,
    String allowedTablesJson,
    String allowedOperationsJson,
    boolean allowTableInfo,
    long version,
    Instant revokedAt,
    Instant createdAt,
    Instant updatedAt
) {
    public boolean revoked() {
        return revokedAt != null;
    }
}
