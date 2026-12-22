package com.harrystation.ingest.driver;

import java.time.Instant;

public record JdbcDriverRecord(
    long id,
    String code,
    String name,
    String driverClass,
    Long jarFileId,
    String jarOriginalName,
    String jarStoredPath,
    Long jarSizeBytes,
    String jarSha256,
    String versionLabel,
    boolean builtin,
    boolean enabled,
    String lifecycleStatus,
    Instant createdAt,
    Instant updatedAt
) {
}
