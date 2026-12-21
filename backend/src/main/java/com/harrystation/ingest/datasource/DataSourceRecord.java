package com.harrystation.ingest.datasource;

import java.time.Instant;

public record DataSourceRecord(
    Long id,
    String name,
    String dbType,
    String host,
    Integer port,
    String dbName,
    String jdbcUrl,
    String username,
    String passwordCipher,
    boolean enabled,
    Instant createdAt,
    Instant updatedAt
) {
}
