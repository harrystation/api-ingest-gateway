package com.harrystation.ingest.metadata;

public record TableMetadata(
    String catalog,
    String schema,
    String table,
    String type
) {
}
