package com.harrystation.ingest.data;

/**
 * Frozen table-info request shape. This is intentionally separate from
 * DataRequest so TABLE_INFO never enters the CRUD operation enum or input
 * plugin parser.
 */
public record TableInfoRequest(
    String requestId,
    String catalog,
    String schema,
    String table,
    boolean includeSample
) {
}
