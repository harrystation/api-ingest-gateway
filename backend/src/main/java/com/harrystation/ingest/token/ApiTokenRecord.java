package com.harrystation.ingest.token;

import java.time.Instant;

public record ApiTokenRecord(
    Long id,
    String name,
    long dataSourceId,
    String inputPluginCode,
    String tokenHash,
    String tokenPrefix,
    String allowedTablesJson,
    String allowedOperationsJson,
    boolean enabled,
    Instant expiresAt,
    Instant revokedAt,
    Instant lastUsedAt,
    Instant createdAt,
    Instant updatedAt
) {
    public boolean revoked() {
        return revokedAt != null;
    }

    public boolean expiredAt(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    public boolean activeAt(Instant now) {
        return enabled && revokedAt == null && !expiredAt(now);
    }
}
