package com.harrystation.ingest.token;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.harrystation.ingest.data.dto.DataOperation;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = false)
public record ApiTokenRequest(
    String name,
    Long dataSourceId,
    String inputPluginCode,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    Boolean enabled,
    Instant expiresAt
) {
}
