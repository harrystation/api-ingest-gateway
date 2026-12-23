package com.harrystation.ingest.grant;

import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.token.TableIdentity;
import java.time.Instant;
import java.util.List;

public record DataSourceGrantResponse(
    String id,
    String userId,
    String username,
    String dataSourceId,
    String dataSourceName,
    boolean dataSourceEnabled,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    boolean allowTableInfo,
    List<DataOperation> effectiveAllowedOperations,
    boolean effectiveAllowTableInfo,
    long version,
    boolean revoked,
    Instant revokedAt,
    Instant createdAt,
    Instant updatedAt,
    int userTokensRevoked
) {
}
