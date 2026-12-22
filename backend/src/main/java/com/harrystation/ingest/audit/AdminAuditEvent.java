package com.harrystation.ingest.audit;

public record AdminAuditEvent(
    String action,
    String objectType,
    String objectId,
    String summary
) {
}
