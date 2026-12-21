package com.harrystation.ingest.data.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import tools.jackson.databind.JsonNode;

@JsonIgnoreProperties(ignoreUnknown = false)
public record WhereCondition(
    String column,
    WhereOperator op,
    JsonNode value,
    List<JsonNode> values
) {
}
