package com.harrystation.ingest.driver;

import java.time.Instant;

public record DriverResponse(
    String id,
    String code,
    String name,
    String driverClass,
    String versionLabel,
    boolean builtin,
    boolean enabled,
    String lifecycleStatus,
    String jarFileName,
    Long jarSizeBytes,
    String jarSha256,
    long dataSourceCount,
    Instant createdAt,
    Instant updatedAt
) {
    public static DriverResponse from(JdbcDriverRecord record, long dataSourceCount) {
        return new DriverResponse(
            Long.toString(record.id()),
            record.code(),
            record.name(),
            record.driverClass(),
            record.versionLabel(),
            record.builtin(),
            record.enabled(),
            record.lifecycleStatus(),
            record.jarOriginalName(),
            record.jarSizeBytes(),
            record.jarSha256(),
            dataSourceCount,
            record.createdAt(),
            record.updatedAt());
    }

    public static DriverResponse from(JdbcDriverRecord record) {
        return from(record, 0);
    }
}
