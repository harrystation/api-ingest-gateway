package com.harrystation.ingest.auth;

import java.time.Instant;

public record UserRecord(
    long id,
    String username,
    String passwordHash,
    String role,
    boolean enabled,
    int tokenVersion,
    boolean mustChangePassword,
    Instant createdAt,
    Instant updatedAt
) {
    public boolean isAdmin() {
        return "ADMIN".equalsIgnoreCase(role);
    }
}
