package com.harrystation.ingest.auth;

public record AuthUser(
    long id,
    String username,
    String role,
    int tokenVersion,
    boolean mustChangePassword
) {
    public boolean isAdmin() {
        return "ADMIN".equalsIgnoreCase(role);
    }
}
