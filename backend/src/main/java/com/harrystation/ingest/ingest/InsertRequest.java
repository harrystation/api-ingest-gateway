package com.harrystation.ingest.ingest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

@JsonIgnoreProperties(ignoreUnknown = true)
public record InsertRequest(
    String requestId,

    @NotBlank(message = "table 不能为空")
    String table,

    @JsonProperty("insert_data")
    @NotNull(message = "insert_data 不能为空")
    JsonNode insertData
) {
}
