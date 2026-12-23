package com.harrystation.ingest.datasource;

import com.harrystation.ingest.data.dto.DataOperation;
import java.time.Instant;
import java.util.List;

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
    Instant updatedAt,
    List<DataOperation> allowedOperations,
    boolean allowTableInfo
) {
    public static final List<DataOperation> ALL_OPERATIONS = List.of(
        DataOperation.INSERT,
        DataOperation.SELECT,
        DataOperation.UPDATE,
        DataOperation.DELETE);

    public DataSourceRecord {
        allowedOperations = allowedOperations == null ? ALL_OPERATIONS : List.copyOf(allowedOperations);
    }

    /**
     * Compatibility constructor for existing call sites/tests that predate the
     * V1.2 capability fields. It deliberately represents the V1.1 defaults.
     */
    public DataSourceRecord(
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
        this(
            id, name, dbType, driverId, jdbcUrl, username, passwordCipher, writePolicy,
            poolMax, poolMin, maxConcurrency, connectionTimeoutMs, timezone, enabled,
            version, createdAt, updatedAt, ALL_OPERATIONS, false);
    }

    public boolean hasPassword() {
        return passwordCipher != null && !passwordCipher.isBlank();
    }
}
