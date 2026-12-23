package com.harrystation.ingest.datasource;

import com.harrystation.ingest.data.dto.DataOperation;
import java.time.Instant;
import java.util.List;

public record DataSourceResponse(
    String id,
    String name,
    String driverId,
    String driverCode,
    String driverName,
    String jdbcUrl,
    boolean jdbcUrlMasked,
    String username,
    boolean hasPassword,
    WritePolicy writePolicy,
    int poolMax,
    int poolMin,
    int maxConcurrency,
    int connectionTimeoutMs,
    String timezone,
    boolean enabled,
    long version,
    Instant createdAt,
    Instant updatedAt,
    List<DataOperation> allowedOperations,
    boolean allowTableInfo
) {
    public static DataSourceResponse from(DataSourceRecord record, String driverName) {
        return new DataSourceResponse(
            record.id() == null ? null : Long.toString(record.id()),
            record.name(),
            record.driverId() == null ? null : Long.toString(record.driverId()),
            record.dbType(),
            driverName,
            JdbcUrlPolicy.sanitizeForDisplay(record.jdbcUrl()),
            JdbcUrlPolicy.hasEmbeddedCredentials(record.jdbcUrl()),
            record.username(),
            record.hasPassword(),
            record.writePolicy(),
            record.poolMax(),
            record.poolMin(),
            record.maxConcurrency(),
            record.connectionTimeoutMs(),
            record.timezone(),
            record.enabled(),
            record.version(),
            record.createdAt(),
            record.updatedAt(),
            record.allowedOperations(),
            record.allowTableInfo());
    }
}
