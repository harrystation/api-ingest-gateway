package com.harrystation.ingest.data.parse;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataRequest;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict JSON parser for the frozen data request contract.
 *
 * <p>The Step 4 JSON input plugin must use this parser so worker-thread parsing
 * and the Step 1 contract tests use exactly the same Jackson configuration.</p>
 *
 * <p>Parser-level rejections: unknown object fields, duplicate JSON keys,
 * trailing tokens, invalid enum names/case, floats or strings used for integer
 * fields. Semantic rules (missing required fields, empty arrays, operation-specific
 * fields, where value rules, table/column authorization) belong to the later
 * validator, not this parser.</p>
 */
@Component
public class DataRequestJsonParser {

    private final JsonMapper mapper;

    public DataRequestJsonParser() {
        this.mapper = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    }

    public DataRequest parse(String json) {
        try {
            return mapper.readValue(json, DataRequest.class);
        } catch (JacksonException ex) {
            throw invalidContract();
        }
    }

    public DataRequest parse(byte[] json) {
        try {
            return mapper.readValue(json, DataRequest.class);
        } catch (JacksonException ex) {
            throw invalidContract();
        }
    }

    public DataRequest parse(byte[] json, int offset, int length) {
        try {
            return mapper.readValue(json, offset, length, DataRequest.class);
        } catch (JacksonException ex) {
            throw invalidContract();
        }
    }

    public DataRequest parseUtf8(byte[] json) {
        return parse(new String(json, StandardCharsets.UTF_8));
    }

    private static ApiException invalidContract() {
        return new ApiException(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_ERROR",
            "请求体不符合 JSON 数据契约");
    }
}
