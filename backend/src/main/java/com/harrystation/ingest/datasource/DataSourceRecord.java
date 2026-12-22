package com.harrystation.ingest.datasource;

import java.time.Instant;

public record DataSourceRecord(
    Long id,
    String name,
    String dbType,
    Long driverId,
    String jdbcUrl,
    String username,
    String passwordCipher,
    WritePolicy writePolicy,
    int poolMax,
    int poolMin,
    int maxConcurrency,
    int connectionTimeoutMs,
    String timezone,
    boolean enabled,
    long version,
    Instant createdAt,
    Instant updatedAt
) {
    public boolean hasPassword() {
        return passwordCipher != null && !passwordCipher.isBlank();
    }
}
