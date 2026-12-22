package com.harrystation.ingest.driver;

import java.time.Instant;

public record PluginFileRecord(
    long id,
    String kind,
    String originalName,
    String storedPath,
    long sizeBytes,
    String sha256,
    Long uploadedBy,
    String status,
    Instant createdAt
) {
}
