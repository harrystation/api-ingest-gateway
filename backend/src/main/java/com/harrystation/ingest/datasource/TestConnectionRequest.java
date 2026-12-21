package com.harrystation.ingest.datasource;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TestConnectionRequest(
    Long id,
    String dbType,
    String host,
    Integer port,
    String dbName,
    String jdbcUrl,
    String username,
    String password
) {
}
