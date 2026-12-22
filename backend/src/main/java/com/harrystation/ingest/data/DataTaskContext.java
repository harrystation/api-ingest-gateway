package com.harrystation.ingest.data;

public record DataTaskContext(
    long tokenId,
    long expectedDataSourceId,
    String expectedPluginCode,
    byte[] body,
    String traceId,
    long enqueuedNanos
) {
}
