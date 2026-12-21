package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.harrystation.ingest.common.ErrorResponse;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.data.dto.DataRequest;
import com.harrystation.ingest.data.dto.WhereOperator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class ApiContractDtoTests {

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void insertRequestFollowsFrozenContract() throws Exception {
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
        DataRequest request = objectMapper.readValue(json, DataRequest.class);
        assertEquals(DataOperation.INSERT, request.operation());
        assertEquals("ai_score", request.table());
        assertEquals("run-1", request.requestId());
        assertEquals(1, request.rows().size());
        assertNotNull(request.rows().get(0).get("score"));
        assertNull(request.where());
    }

    @Test
    void whereOperatorsUseFrozenJsonNames() throws Exception {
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
        DataRequest request = objectMapper.readValue(json, DataRequest.class);
        assertEquals(DataOperation.SELECT, request.operation());
        assertEquals(WhereOperator.IN, request.where().get(0).op());
        assertEquals(WhereOperator.IS_NOT_NULL, request.where().get(1).op());
        assertEquals(100, request.limit());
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
}
