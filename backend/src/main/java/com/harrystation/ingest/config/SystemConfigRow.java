package com.harrystation.ingest.config;

import java.time.Instant;

public record SystemConfigRow(
    String key,
    String value,
    String valueType,
    String groupName,
    String description,
    boolean restartRequired,
    long version,
    String updatedBy,
    Instant updatedAt
) {
}
