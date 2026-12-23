package com.harrystation.ingest.token;

import com.fasterxml.jackson.annotation.JsonAnySetter;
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
    Instant expiresAt,
    Boolean allowTableInfo
) {
    /** Compatibility constructor for pre-Step-3 admin token callers/tests. */
    public ApiTokenRequest(
        String name,
        Long dataSourceId,
        String inputPluginCode,
        List<TableIdentity> allowedTables,
        List<DataOperation> allowedOperations,
        Boolean enabled,
        Instant expiresAt
    ) {
        this(
            name, dataSourceId, inputPluginCode, allowedTables, allowedOperations,
            enabled, expiresAt, null);
    }

    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("不支持的字段: " + name);
    }
}
