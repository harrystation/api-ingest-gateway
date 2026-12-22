package com.harrystation.ingest.datasource;

public record TestConnectionRequest(
    Long driverId,
    String jdbcUrl,
    String username,
    String password,
    Integer connectionTimeoutMs
) {
}
