package com.harrystation.ingest.token;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.harrystation.ingest.data.dto.DataOperation;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = false)
public record UserTokenCreateRequest(
    String name,
    Long dataSourceId,
    List<TableIdentity> allowedTables,
    List<DataOperation> allowedOperations,
    Boolean allowTableInfo,
    Boolean enabled,
    Instant expiresAt
) {
    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        throw new IllegalArgumentException("不支持的字段: " + name);
    }
}
