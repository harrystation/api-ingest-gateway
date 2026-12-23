package com.harrystation.ingest.grant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = false)
public record DataSourceGrantRevokeRequest(Long version) {
}
