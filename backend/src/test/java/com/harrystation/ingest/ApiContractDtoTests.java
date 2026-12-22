package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.ErrorResponse;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.data.dto.DataRequest;
import com.harrystation.ingest.data.dto.WhereOperator;
import com.harrystation.ingest.data.parse.DataRequestJsonParser;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class ApiContractDtoTests {

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DataRequestJsonParser parser;

    @Test
    void insertRequestFollowsFrozenContract() {
        String json = """
            {
              "requestId": "run-1",
              "operation": "INSERT",
              "table": "ai_score",
              "rows": [
                {"user_id": 1001, "score": "92.5", "summary": "测试"}
              ]
            }
            """;
        DataRequest request = parser.parse(utf8(json));
        assertEquals(DataOperation.INSERT, request.operation());
        assertEquals("ai_score", request.table());
        assertEquals("run-1", request.requestId());
        assertEquals(1, request.rows().size());
        assertNotNull(request.rows().get(0).get("score"));
        assertNull(request.where());
    }

    @Test
    void validChineseTextIsPreserved() {
        String json = """
            {
              "operation": "INSERT",
              "table": "ai_score",
              "rows": [{"name": "中文测试"}]
            }
            """;
        DataRequest request = parser.parse(utf8(json));
        assertEquals("中文测试", request.rows().get(0).get("name").asText());
    }

    @Test
    void whereOperatorsUseFrozenJsonNames() {
        String json = """
            {
              "operation": "SELECT",
              "table": "ai_score",
              "columns": ["user_id", "score"],
              "where": [
                {"column": "user_id", "op": "in", "values": ["1001", "1002"]},
                {"column": "score", "op": "isNotNull"}
              ],
              "limit": 100
            }
            """;
        DataRequest request = parser.parse(utf8(json));
        assertEquals(DataOperation.SELECT, request.operation());
        assertEquals(WhereOperator.IN, request.where().get(0).op());
        assertEquals(WhereOperator.IS_NOT_NULL, request.where().get(1).op());
        assertEquals(100, request.limit());
    }

    @Test
    void parserRejectsUnknownTopLevelField() {
        assertParserValidationError("""
            {
              "operation": "INSERT",
              "table": "ai_score",
              "rows": [{"user_id": 1001}],
              "unknownField": true
            }
            """);
    }

    @Test
    void parserRejectsUnknownWhereField() {
        assertParserValidationError("""
            {
              "operation": "SELECT",
              "table": "ai_score",
              "columns": ["user_id"],
              "where": [
                {"column": "user_id", "op": "eq", "value": "1001", "unknownField": true}
              ]
            }
            """);
    }

    @Test
    void parserRejectsEnumCaseMismatch() {
        assertParserValidationError("""
            {
              "operation": "insert",
              "table": "ai_score",
              "rows": [{"user_id": 1001}]
            }
            """);
        assertParserValidationError("""
            {
              "operation": "SELECT",
              "table": "ai_score",
              "columns": ["user_id"],
              "where": [{"column": "user_id", "op": "EQ", "value": "1001"}]
            }
            """);
    }

    @Test
    void parserRejectsDuplicateJsonKey() {
        assertParserValidationError("""
            {
              "operation": "INSERT",
              "operation": "DELETE",
              "table": "ai_score",
              "rows": [{"user_id": 1001}]
            }
            """);
    }

    @Test
    void parserRejectsNestedDuplicateJsonKey() {
        assertParserValidationError("""
            {
              "operation": "INSERT",
              "table": "ai_score",
              "rows": [{"user_id": 1001, "user_id": 1002}]
            }
            """);
    }

    @Test
    void parserRejectsFloatOrStringLimit() {
        assertParserValidationError("""
            {
              "operation": "SELECT",
              "table": "ai_score",
              "columns": ["user_id"],
              "limit": 100.0
            }
            """);
        assertParserValidationError("""
            {
              "operation": "SELECT",
              "table": "ai_score",
              "columns": ["user_id"],
              "limit": "100"
            }
            """);
    }

    @Test
    void parserRejectsTrailingJson() {
        String json = """
            {"operation":"INSERT","table":"ai_score","rows":[{"user_id":1001}]}
            {"trailing":true}
            """;
        assertParserValidationError(json);
    }

    @Test
    void parserRejectsInvalidUtf8InsideStringValue() throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(utf8("{\"operation\":\"INSERT\",\"table\":\"ai_score\",\"rows\":[{\"name\":\""));
        body.write(0xC3);
        body.write(0x28);
        body.write(utf8("\"}]}"));

        ApiException exception = assertThrows(ApiException.class, () -> parser.parse(body.toByteArray()));
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals("VALIDATION_ERROR", exception.getCode());
    }

    @Test
    void parserLeavesSemanticValidationToTheValidator() {
        // The parser accepts a semantically incomplete UPDATE; the later validator
        // must reject it with WHERE_REQUIRED. This test freezes that boundary.
        DataRequest request = parser.parse(utf8("""
            {
              "operation": "UPDATE",
              "table": "ai_score",
              "values": {"score": "95"}
            }
            """));
        assertEquals(DataOperation.UPDATE, request.operation());
        assertNull(request.where());
    }

    @Test
    void errorResponseOmitsNullFields() throws Exception {
        ErrorResponse response = new ErrorResponse(
            "VALIDATION_ERROR",
            "bad request",
            "trace-1",
            "request-1",
            null,
            null,
            null);
        String json = objectMapper.writeValueAsString(response);
        assertFalse(json.contains("sqlState"));
        assertFalse(json.contains("vendorCode"));
        assertFalse(json.contains("details"));
        assertTrue(json.contains("\"requestId\":\"request-1\""));
    }

    private DataRequest parse(String json) {
        return parser.parse(utf8(json));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private void assertParserValidationError(String json) {
        ApiException exception = assertThrows(ApiException.class, () -> parse(json));
        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals("VALIDATION_ERROR", exception.getCode());
    }
}
