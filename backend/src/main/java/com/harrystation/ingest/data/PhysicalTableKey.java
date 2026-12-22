package com.harrystation.ingest.data;

/**
 * Actual catalog/schema/table identity returned by the target database
 * metadata, not a client-supplied name.
 */
public record PhysicalTableKey(
    String catalog,
    String schema,
    String table
) {
}
