package com.harrystation.ingest.data.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * Frozen V1.1 request DTO for POST /api/v1/data.
 *
 * <p>The JSON plugin parses this shape in a worker thread. The common validator
 * applies operation-specific rules and the token scope before any SQL is built.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record DataRequest(
    String requestId,
    DataOperation operation,
    String table,
    String catalog,
    String schema,
    List<Map<String, JsonNode>> rows,
    List<String> columns,
    Map<String, JsonNode> values,
    List<WhereCondition> where,
    Integer limit
) {
}
