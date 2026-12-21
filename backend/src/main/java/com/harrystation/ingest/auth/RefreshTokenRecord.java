package com.harrystation.ingest.auth;

import java.time.Instant;

public record RefreshTokenRecord(
    long id,
    long userId,
    String tokenHash,
    String familyId,
    Instant expiresAt,
    Instant consumedAt,
    Instant revokedAt,
    Instant createdAt
) {
    public boolean activeAt(Instant now) {
        return revokedAt == null
            && consumedAt == null
            && expiresAt != null
            && expiresAt.isAfter(now);
    }
}
