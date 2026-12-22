package com.harrystation.ingest.token;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class ApiTokenCodec {

    private final ObjectMapper objectMapper;

    public ApiTokenCodec(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String writeTables(List<TableIdentity> tables) {
        try {
            return objectMapper.writeValueAsString(tables);
        } catch (JacksonException ex) {
            throw invalidConfig();
        }
    }

    public String writeOperations(List<DataOperation> operations) {
        try {
            return objectMapper.writeValueAsString(operations);
        } catch (JacksonException ex) {
            throw invalidConfig();
        }
    }

    public List<TableIdentity> readTables(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (!root.isArray()) {
                throw invalidConfig();
            }
            List<TableIdentity> tables = new ArrayList<>();
            for (JsonNode node : root) {
                if (node.isTextual()) {
                    String table = TableIdentity.normalize(node.asText());
                    if (table != null) {
                        tables.add(new TableIdentity(null, null, table));
                    }
                } else if (node.isObject()) {
                    tables.add(new TableIdentity(
                        requiredTextOrNull(node, "catalog"),
                        requiredTextOrNull(node, "schema"),
                        requiredTextOrNull(node, "table")));
                } else {
                    throw invalidConfig();
                }
            }
            return List.copyOf(tables);
        } catch (JacksonException ex) {
            throw invalidConfig();
        }
    }

    public List<DataOperation> readOperations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (!root.isArray()) {
                throw invalidConfig();
            }
            List<DataOperation> operations = new ArrayList<>();
            for (JsonNode node : root) {
                if (!node.isTextual()) {
                    throw invalidConfig();
                }
                try {
                    operations.add(DataOperation.valueOf(node.asText()));
                } catch (IllegalArgumentException ex) {
                    throw invalidConfig();
                }
            }
            return List.copyOf(operations);
        } catch (JacksonException ex) {
            throw invalidConfig();
        }
    }

    private static String requiredTextOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw invalidConfig();
        }
        return value.asText();
    }

    private static ApiException invalidConfig() {
        return new ApiException(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "TOKEN_CONFIG_INVALID",
            "Token 配置 JSON 不合法");
    }
}
