package com.harrystation.ingest.datasource;

import java.time.Instant;

public record DataSourceResponse(
    Long id,
    String name,
    String dbType,
    String host,
    Integer port,
    String dbName,
    String jdbcUrl,
    String username,
    boolean enabled,
    boolean hasPassword,
    Instant createdAt,
    Instant updatedAt
) {

    public static DataSourceResponse from(DataSourceRecord record) {
        return new DataSourceResponse(
            record.id(),
            record.name(),
            record.dbType(),
            record.host(),
            record.port(),
            record.dbName(),
            record.jdbcUrl(),
            record.username(),
            record.enabled(),
            record.passwordCipher() != null && !record.passwordCipher().isBlank(),
            record.createdAt(),
            record.updatedAt()
        );
    }
}
