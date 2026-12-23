package com.harrystation.ingest.token;

import com.harrystation.ingest.data.dto.DataOperation;
import java.time.Instant;
import java.util.List;

public record ApiTokenResponse(
    String id,
    String name,
    String dataSourceId,
    String inputPluginCode,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    String tokenPrefix,
    boolean enabled,
    boolean revoked,
    boolean expired,
    Instant expiresAt,
    Instant revokedAt,
    Instant lastUsedAt,
    Instant createdAt,
    Instant updatedAt,
    String ownerType,
    String ownerUserId,
    String ownerUsername,
    String grantId,
    Long grantVersion,
    boolean allowTableInfo,
    List<TableIdentity> effectiveAllowedTables,
    List<DataOperation> effectiveAllowedOperations,
    boolean effectiveAllowTableInfo
) {
}
