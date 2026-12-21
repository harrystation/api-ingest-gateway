package com.harrystation.ingest.apikey;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiKeyResponse(
    Long id,
    String name,
    Long dataSourceId,
    String keyPrefix,
    List<String> allowedTables,
    boolean enabled,
    Instant createdAt,
    Instant updatedAt,
    String key
) {

    public static ApiKeyResponse from(ApiKeyRecord record, List<String> allowedTables, String rawKey) {
        return new ApiKeyResponse(
            record.id(),
            record.name(),
            record.dataSourceId(),
            record.keyPrefix(),
            allowedTables,
            record.enabled(),
            record.createdAt(),
            record.updatedAt(),
            rawKey
        );
    }
}
