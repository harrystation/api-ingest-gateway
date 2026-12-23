package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.apikey.ApiKeyCreateRequest;
import com.harrystation.ingest.apikey.ApiKeyResponse;
import com.harrystation.ingest.apikey.ApiKeyService;
import com.harrystation.ingest.apikey.ApiKeyUpdateRequest;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

class Step4LegacyCapabilityTests extends Step4TestSupport {

    @Autowired
    private ApiKeyService apiKeyService;

    @Test
    void apiKeyConfigurationAndLegacyInsertObeyInsertCapability() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true);
        long dataSourceId = Long.parseLong(dataSource.id());
        ApiKeyResponse key = apiKeyService.create(new ApiKeyCreateRequest(
            "step4-legacy-" + suffix(), dataSourceId, List.of("AI_SCORE")));
        finishLegacy(key.key(), """
            {"table":"AI_SCORE","insert_data":[{"CODE":"legacy-ok","USER_ID":1}]}
            """)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
        assertEquals(1, rowCount(target, "AI_SCORE"));

        dataSourceService.update(dataSourceId, new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.SELECT), true));
        finishLegacy(key.key(), """
            {"table":"AI_SCORE","insert_data":[{"CODE":"legacy-denied","USER_ID":2}]}
            """)
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403))
            .andExpect(jsonPath("$.message").value("数据源当前未允许 INSERT"));
        assertEquals(1, rowCount(target, "AI_SCORE"));

        ApiException create = assertThrows(ApiException.class, () -> apiKeyService.create(
            new ApiKeyCreateRequest("step4-legacy-denied-" + suffix(), dataSourceId, List.of("AI_SCORE"))));
        assertEquals(400, create.getStatus().value());
        assertEquals("VALIDATION_ERROR", create.getCode());
        ApiException enable = assertThrows(ApiException.class, () -> apiKeyService.update(
            key.id(),
            new ApiKeyUpdateRequest(key.name(), List.of("AI_SCORE"), true)));
        assertEquals(400, enable.getStatus().value());
        ApiKeyResponse disabled = apiKeyService.update(
            key.id(),
            new ApiKeyUpdateRequest(key.name(), List.of("AI_SCORE"), false));
        assertEquals(false, disabled.enabled());
        ApiException reenable = assertThrows(ApiException.class, () -> apiKeyService.update(
            key.id(),
            new ApiKeyUpdateRequest(key.name(), List.of("AI_SCORE"), true)));
        assertEquals(400, reenable.getStatus().value());

        mockMvc.perform(post("/api/v1/table-info")
                .header("X-API-Key", key.key())
                .contentType(MediaType.APPLICATION_JSON)
                .content(tableInfoBody(false)))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void dataSourceWithoutInsertCannotCreateAnApiKey() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse selectOnly = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        ApiException failure = assertThrows(ApiException.class, () -> apiKeyService.create(
            new ApiKeyCreateRequest(
                "step4-no-insert-" + suffix(),
                Long.parseLong(selectOnly.id()),
                List.of("AI_SCORE"))));
        assertEquals(400, failure.getStatus().value());
        assertEquals("VALIDATION_ERROR", failure.getCode());
    }

    private org.springframework.test.web.servlet.ResultActions finishLegacy(
        String rawKey,
        String body
    ) throws Exception {
        MvcResult initial = mockMvc.perform(post("/api/insert")
                .header("X-API-Key", rawKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        return mockMvc.perform(asyncDispatch(initial));
    }
}
