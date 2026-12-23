package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** Strict byte-based parser for the dedicated table-info JSON contract. */
@Component
public class TableInfoRequestJsonParser {

    private final JsonMapper mapper;

    public TableInfoRequestJsonParser() {
        this.mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    }

    public TableInfoRequest parse(byte[] json) {
        if (json == null || json.length == 0) {
            throw invalidContract();
        }
        try {
            var node = mapper.readTree(json);
            if (node instanceof tools.jackson.databind.node.ObjectNode object && !object.has("includeSample")) {
                object.put("includeSample", false);
            }
            return mapper.treeToValue(node, TableInfoRequest.class);
        } catch (JacksonException ex) {
            throw invalidContract();
        }
    }

    private static ApiException invalidContract() {
        return new ApiException(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_ERROR",
            "请求体不符合 table-info JSON 契约");
    }
}
