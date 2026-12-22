package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.config.ConfigKeys;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Step 8 contract probes. These tests use the HTTP stack rather than only
 * parsing the OpenAPI document, and exercise the shapes/headers that the
 * release contract promises.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Step8ContractTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void prepareAdmin() {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
    }

    @Test
    void cookieCsrfOriginAndErrorStatusesMatchTheContract() throws Exception {
        AuthTestSupport.Session admin = admin();
        String refreshCookie = admin.setCookieHeaders().stream()
            .filter(value -> value.startsWith("refresh_token="))
            .findFirst()
            .orElseThrow();
        String csrfCookie = admin.setCookieHeaders().stream()
            .filter(value -> value.startsWith("csrf_token="))
            .findFirst()
            .orElseThrow();
        assertTrue(refreshCookie.contains("HttpOnly"));
        assertTrue(refreshCookie.contains("SameSite=Strict"));
        assertTrue(refreshCookie.contains("Path=/api/auth"));
        assertFalse(csrfCookie.contains("HttpOnly"));
        assertTrue(csrfCookie.contains("Path=/"));

        mockMvc.perform(post("/api/auth/login")
                .header("Origin", "http://evil.example")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "username", "admin",
                    "password", "admin"))))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ORIGIN_FORBIDDEN"))
            .andExpect(jsonPath("$.traceId").isNotEmpty());

        mockMvc.perform(post("/api/auth/refresh").cookie(admin.cookies()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        mockMvc.perform(get("/api/auth/me"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
            .andExpect(jsonPath("$.message").isNotEmpty())
            .andExpect(jsonPath("$.traceId").isNotEmpty());

        String username = "contract-user-" + UUID.randomUUID().toString().substring(0, 8);
        try {
            mockMvc.perform(post("/api/admin/users")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of(
                        "username", username,
                        "password", "ContractUser-9!",
                        "role", "USER",
                        "enabled", true))))
                .andExpect(status().isOk());
            jdbcTemplate.update(
                "UPDATE sys_user SET must_change_password = FALSE WHERE username = ?",
                username);
            AuthTestSupport.Session user = AuthTestSupport.login(
                mockMvc, objectMapper, username, "ContractUser-9!");
            mockMvc.perform(get("/api/admin/settings")
                    .header("Authorization", user.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        } finally {
            jdbcTemplate.update("DELETE FROM sys_user WHERE username = ?", username);
        }
    }

    @Test
    void settingsRuntimePagingAndCompatibilityArraysMatchTheContract() throws Exception {
        AuthTestSupport.Session admin = admin();

        JsonNode settings = json(mockMvc.perform(get("/api/admin/settings")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").isNumber())
            .andExpect(jsonPath("$.items").isArray())
            .andReturn());
        JsonNode queue = item(settings, ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY);
        assertNotNull(queue);
        assertTrue(queue.has("defaultValue"));
        assertTrue(queue.has("effectiveValue"));
        assertTrue(queue.has("pendingRestart"));
        assertTrue(queue.has("dynamic"));
        for (JsonNode setting : settings.get("items")) {
            assertFalse(setting.get("key").asText().matches("(?i).*(password|secret|credential|token|api[_-]?key).*"));
        }
        assertTrue(item(settings, "metadata.cache-ttl-seconds") == null);

        for (String path : List.of(
            "/api/admin/users/page",
            "/api/admin/jdbc-drivers/page",
            "/api/admin/datasources/page",
            "/api/admin/tokens/page",
            "/api/admin/api-keys/page",
            "/api/admin/logs/page",
            "/api/admin/data-call-logs",
            "/api/admin/audit-logs",
            "/api/admin/cleanup-runs")) {
            mockMvc.perform(get(path).header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.pageSize").value(20))
                .andExpect(jsonPath("$.total").isNumber())
                .andExpect(jsonPath("$.items").isArray());
        }
        for (String path : List.of("/api/admin/users", "/api/admin/logs", "/api/admin/jdbc-drivers")) {
            mockMvc.perform(get(path).header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        }

        for (String path : List.of("/api/admin/runtime", "/api/admin/data-runtime")) {
            JsonNode runtime = json(mockMvc.perform(get(path)
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn());
            assertTrue(runtime.has("configuration"));
            assertTrue(runtime.has("effectiveConfiguration"));
            assertTrue(runtime.has("pendingRestart"));
            assertTrue(runtime.has("restartRequired"));
            assertTrue(runtime.has("draining"));
            assertTrue(runtime.has("metrics"));
            assertTrue(runtime.has("connectionPools"));
            assertTrue(runtime.get("metrics").has("sourceLimits"));
        }

        long original = Long.parseLong(queue.get("value").asText());
        long target = original == 100 ? 50 : 100;
        try {
            JsonNode updated = json(mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(settings, ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY,
                        Long.toString(target))))
                .andExpect(status().isOk())
                .andReturn());
            JsonNode pending = item(updated, ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY);
            assertEquals(Long.toString(target), pending.get("value").asText());
            assertEquals(Long.toString(original), pending.get("effectiveValue").asText());
            assertTrue(pending.get("pendingRestart").asBoolean());
            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(updated, ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY,
                        Long.toString(original))))
                .andExpect(status().isOk());
        } finally {
            // Restore even if an assertion failed after the first save.
            JsonNode current = json(mockMvc.perform(get("/api/admin/settings")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn());
            JsonNode row = item(current, ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY);
            if (row != null && !Long.toString(original).equals(row.get("value").asText())) {
                mockMvc.perform(put("/api/admin/settings")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody(current, ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY,
                            Long.toString(original))))
                    .andExpect(status().isOk());
            }
        }
    }

    private AuthTestSupport.Session admin() throws Exception {
        return AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin");
    }

    private String updateBody(JsonNode snapshot, String key, String value) throws Exception {
        JsonNode row = item(snapshot, key);
        assertNotNull(row);
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("key", key);
        change.put("value", value);
        change.put("version", row.get("version").asLong());
        return objectMapper.writeValueAsString(Map.of(
            "version", snapshot.get("version").asLong(),
            "changes", List.of(change)));
    }

    private static JsonNode item(JsonNode snapshot, String key) {
        for (JsonNode item : snapshot.get("items")) {
            if (key.equals(item.get("key").asText())) {
                return item;
            }
        }
        return null;
    }

    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
