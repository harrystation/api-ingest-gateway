package com.harrystation.ingest.audit;

import java.time.Instant;

public record AdminAuditEntry(
    Long id,
    Long actorId,
    String actorUsername,
    String action,
    String objectType,
    String objectId,
    String result,
    String summary,
    String sourceIp,
    String traceId,
    Instant createdAt
) {
}
