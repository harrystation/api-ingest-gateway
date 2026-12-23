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
    Instant updatedAt,
    String ownerType,
    Long ownerUserId,
    Long grantId,
    Long grantVersion,
    boolean allowTableInfo
) {
    public ApiTokenRecord {
        ownerType = ownerType == null || ownerType.isBlank() ? "ADMIN" : ownerType;
    }

    /**
     * Compatibility constructor for pre-Step-3 call sites. Historical rows are
     * ADMIN tokens with no owner/grant and table-info disabled.
     */
    public ApiTokenRecord(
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
        this(
            id, name, dataSourceId, inputPluginCode, tokenHash, tokenPrefix,
            allowedTablesJson, allowedOperationsJson, enabled, expiresAt, revokedAt,
            lastUsedAt, createdAt, updatedAt, "ADMIN", null, null, null, false);
    }

    public boolean revoked() {
        return revokedAt != null;
    }

    public boolean isUserOwned() {
        return "USER".equalsIgnoreCase(ownerType);
    }

    public boolean isAdminOwned() {
        return "ADMIN".equalsIgnoreCase(ownerType);
    }

    public boolean expiredAt(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    public boolean activeAt(Instant now) {
        return enabled && revokedAt == null && !expiredAt(now);
    }
}
