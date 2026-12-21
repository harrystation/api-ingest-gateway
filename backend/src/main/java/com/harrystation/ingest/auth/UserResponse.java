package com.harrystation.ingest.auth;

public record UserResponse(
    String id,
    String username,
    String role,
    boolean enabled,
    boolean mustChangePassword
) {
    public static UserResponse from(UserRecord user) {
        return new UserResponse(
            Long.toString(user.id()),
            user.username(),
            user.role(),
            user.enabled(),
            user.mustChangePassword());
    }
}
