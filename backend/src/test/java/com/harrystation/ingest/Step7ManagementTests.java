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
import com.harrystation.ingest.cleanup.RetentionCleanupService;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigRow;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.DataCallLogEntry;
import com.harrystation.ingest.data.DataCallLogRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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

@SpringBootTest
@AutoConfigureMockMvc
class Step7ManagementTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SystemConfigService configService;

    @Autowired
    private DataCallLogRepository dataCallLogRepository;

    @Autowired
    private RetentionCleanupService cleanupService;

    @BeforeEach
    void prepareAdmin() {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
    }

    @Test
    void settingsCenterListsSafeRowsUpdatesWithVersionAndAudits() throws Exception {
        AuthTestSupport.Session admin = admin();
        SystemConfigRow original = setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
        try {
            MvcResult list = mockMvc.perform(get("/api/admin/settings")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode rows = objectMapper.readTree(list.getResponse().getContentAsString());
            assertEquals("10",
                settingRow(rows, ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY).get("value").asText());
            assertNotNull(settingRow(rows, ConfigKeys.CLEANUP_SCHEDULE));
            assertNotNull(settingRow(rows, ConfigKeys.AUTH_REGISTRATION_ENABLED));
            assertEquals(original.version(), settingRow(rows, ConfigKeys.AUTH_LOGIN_MAX_FAILURES)
                .get("version").asLong());

            MvcResult updated = mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, "7", original.version())))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode updatedRows = objectMapper.readTree(updated.getResponse().getContentAsString());
            JsonNode row = settingRow(updatedRows, ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
            assertEquals("7", row.get("value").asText());
            assertEquals(original.version() + 1, row.get("version").asLong());
            assertEquals(7, configService.getInt(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, 5));

            MvcResult audits = mockMvc.perform(get("/api/admin/audit-logs")
                    .header("Authorization", admin.bearer())
                    .param("actor", "admin")
                    .param("action", "PUT /api/admin/settings")
                    .param("result", "SUCCESS"))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode auditRows = objectMapper.readTree(audits.getResponse().getContentAsString());
            assertTrue(auditRows.size() > 0);
            JsonNode latest = auditRows.get(0);
            assertEquals("settings", latest.get("objectType").asText());
            assertEquals("SUCCESS", latest.get("result").asText());
            assertEquals("PUT /api/admin/settings -> HTTP 200", latest.get("summary").asText());
            assertFalse(latest.get("summary").asText().contains("7"));

            MvcResult runtime = mockMvc.perform(get("/api/admin/data-runtime")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode snapshot = objectMapper.readTree(runtime.getResponse().getContentAsString());
            assertNotNull(snapshot.get("configuration"));
            assertNotNull(snapshot.get("metrics"));
            assertNotNull(snapshot.get("connectionPools"));
            assertFalse(snapshot.get("draining").asBoolean());

            mockMvc.perform(get("/api/admin/settings"))
                .andExpect(status().isUnauthorized());
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, original.value()),
                "test");
        }
    }

    @Test
    void settingsCenterRejectsSensitiveStaleVersionAndInvalidCrossValuesWithoutWrites() throws Exception {
        AuthTestSupport.Session admin = admin();
        String sensitiveKey = "test.secret";
        jdbcTemplate.update(
            "INSERT INTO system_config (config_key, config_value, value_type, group_name, description, "
                + "restart_required) VALUES (?, 'hidden', 'STRING', 'test', 'test', FALSE)",
            sensitiveKey);
        try {
            MvcResult list = mockMvc.perform(get("/api/admin/settings")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode rows = objectMapper.readTree(list.getResponse().getContentAsString());
            assertTrue(settingRow(rows, sensitiveKey) == null);

            SystemConfigRow loginFailures = setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
            long staleVersion = loginFailures.version() == 0 ? 999 : loginFailures.version() - 1;
            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, "6", staleVersion)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "100",
                        setting(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS).version(),
                        ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "15",
                        setting(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS).version())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.DATA_SELECT_MAX_LIMIT, "50",
                        setting(ConfigKeys.DATA_SELECT_MAX_LIMIT).version())))
                .andExpect(status().isBadRequest());

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.CLEANUP_SCHEDULE, "not-a-cron",
                        setting(ConfigKeys.CLEANUP_SCHEDULE).version())))
                .andExpect(status().isBadRequest());

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.STORAGE_JDBC_DIR, "../outside",
                        setting(ConfigKeys.STORAGE_JDBC_DIR).version())))
                .andExpect(status().isBadRequest());

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(sensitiveKey, "changed", 0)))
                .andExpect(status().isBadRequest());

            assertEquals(loginFailures.version(), setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).version());
            assertEquals(loginFailures.value(), setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).value());

            MvcResult audits = mockMvc.perform(get("/api/admin/audit-logs")
                    .header("Authorization", admin.bearer())
                    .param("actor", "admin")
                    .param("action", "PUT /api/admin/settings")
                    .param("result", "FAILED"))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode auditRows = objectMapper.readTree(audits.getResponse().getContentAsString());
            assertTrue(auditRows.size() > 0);
        } finally {
            jdbcTemplate.update("DELETE FROM system_config WHERE config_key = ?", sensitiveKey);
        }
    }

    @Test
    void settingsCenterRejectsCrossThatIsInvalidBeforeRestart() throws Exception {
        AuthTestSupport.Session admin = admin();
        int originalQueueTimeout = configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, 30);
        int originalBudget = configService.getInt(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, 15);
        int originalAsync = configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 50);
        try {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "30",
                    ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "15",
                    ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, "50"),
                "test");
            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, "100",
                        setting(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS).version(),
                        ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "30",
                        setting(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS).version())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

            assertEquals(50, configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 0));
            assertEquals(15, configService.getInt(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, 0));
        } finally {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, Integer.toString(originalQueueTimeout),
                    ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, Integer.toString(originalBudget),
                    ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, Integer.toString(originalAsync)),
                "test");
        }
    }

    @Test
    void dataCallLogsQueryAndFiltersReturnSafeFields() throws Exception {
        AuthTestSupport.Session admin = admin();
        String requestId = "step7-log-" + UUID.randomUUID();
        String traceId = "step7-trace-" + UUID.randomUUID();
        try {
            dataCallLogRepository.insert(new DataCallLogEntry(
                traceId,
                requestId,
                11L,
                22L,
                "json",
                "AI_SCORE",
                "SELECT",
                "SUCCESS",
                0,
                1,
                0,
                true,
                false,
                5L,
                10L,
                15L,
                null,
                null,
                null,
                null));
            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("requestId", requestId)
                    .param("operation", "select")
                    .param("status", "success"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].requestId").value(requestId))
                .andExpect(jsonPath("$[0].operation").value("SELECT"))
                .andExpect(jsonPath("$[0].tableName").value("AI_SCORE"))
                .andExpect(jsonPath("$[0].tokenId").value(11));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        } finally {
            jdbcTemplate.update("DELETE FROM data_call_log WHERE request_id = ?", requestId);
        }
    }

    @Test
    void cleanupRunsDeleteExpiredLogsInBatchesAndExposeHistory() throws Exception {
        AuthTestSupport.Session admin = admin();
        int originalBatchSize = configService.getInt(ConfigKeys.CLEANUP_BATCH_SIZE, 1000);
        long maxRunId = jdbcTemplate.queryForObject(
            "SELECT COALESCE(MAX(id), 0) FROM cleanup_run", Long.class);
        Instant now = Instant.now();
        List<String> oldCallIds = ids(3, "step7-old-call");
        List<String> oldIngestIds = ids(3, "step7-old-ingest");
        List<String> oldAuditActions = ids(3, "STEP7_OLD_AUDIT");
        List<String> recentCallIds = ids(1, "step7-recent-call");
        List<String> recentIngestIds = ids(1, "step7-recent-ingest");
        try {
            configService.updateValues(
                Map.of(ConfigKeys.CLEANUP_BATCH_SIZE, "2"),
                "test");
            for (String requestId : oldCallIds) {
                insertCallLog(requestId, now.minus(31, ChronoUnit.DAYS));
            }
            for (String requestId : oldIngestIds) {
                insertIngestLog(requestId, now.minus(31, ChronoUnit.DAYS));
            }
            for (String action : oldAuditActions) {
                insertAudit(action, now.minus(121, ChronoUnit.DAYS));
            }
            for (String requestId : recentCallIds) {
                insertCallLog(requestId, now);
            }
            for (String requestId : recentIngestIds) {
                insertIngestLog(requestId, now);
            }
            insertAudit("STEP7_RECENT_AUDIT", now);

            MvcResult result = mockMvc.perform(post("/api/admin/cleanup-runs")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode runs = objectMapper.readTree(result.getResponse().getContentAsString());
            assertEquals(3, runs.size());
            for (JsonNode run : runs) {
                assertEquals("SUCCESS", run.get("status").asText());
            }
            assertTrue(count("data_call_log", oldCallIds) == 0);
            assertTrue(count("ingest_log", oldIngestIds) == 0);
            assertTrue(countAuditActions(oldAuditActions) == 0);
            assertTrue(count("data_call_log", recentCallIds) == 1);
            assertTrue(count("ingest_log", recentIngestIds) == 1);

            mockMvc.perform(get("/api/admin/cleanup-runs")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].taskCode").exists());
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.CLEANUP_BATCH_SIZE, Integer.toString(originalBatchSize)),
                "test");
            jdbcTemplate.update("DELETE FROM data_call_log WHERE request_id LIKE 'step7-%'");
            jdbcTemplate.update("DELETE FROM ingest_log WHERE request_id LIKE 'step7-%'");
            jdbcTemplate.update("DELETE FROM admin_audit_log WHERE action LIKE 'STEP7_%'");
            jdbcTemplate.update("DELETE FROM cleanup_run WHERE id > ?", maxRunId);
        }
    }

    private AuthTestSupport.Session admin() throws Exception {
        return AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin");
    }

    private SystemConfigRow setting(String key) {
        return configService.list().stream()
            .filter(row -> row.key().equals(key))
            .findFirst()
            .orElseThrow();
    }

    private String updateBody(Object... triples) throws Exception {
        List<Map<String, Object>> changes = new ArrayList<>();
        for (int i = 0; i < triples.length; i += 3) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("key", triples[i]);
            change.put("value", triples[i + 1]);
            change.put("version", triples[i + 2]);
            changes.add(change);
        }
        return objectMapper.writeValueAsString(Map.of("changes", changes));
    }

    private static JsonNode settingRow(JsonNode rows, String key) {
        for (JsonNode row : rows) {
            if (key.equals(row.get("key").asText())) {
                return row;
            }
        }
        return null;
    }

    private static List<String> ids(int count, String prefix) {
        List<String> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            result.add(prefix + "-" + UUID.randomUUID());
        }
        return result;
    }

    private void insertCallLog(String requestId, Instant createdAt) {
        jdbcTemplate.update(
            "INSERT INTO data_call_log (request_id, status, created_at) VALUES (?, 'SUCCESS', ?)",
            requestId,
            Timestamp.from(createdAt));
    }

    private void insertIngestLog(String requestId, Instant createdAt) {
        jdbcTemplate.update(
            "INSERT INTO ingest_log (request_id, status, created_at) VALUES (?, 'SUCCESS', ?)",
            requestId,
            Timestamp.from(createdAt));
    }

    private void insertAudit(String action, Instant createdAt) {
        jdbcTemplate.update(
            "INSERT INTO admin_audit_log (action, result, created_at) VALUES (?, 'SUCCESS', ?)",
            action,
            Timestamp.from(createdAt));
    }

    private long count(String table, List<String> requestIds) {
        String placeholders = String.join(",", requestIds.stream().map(id -> "?").toList());
        Integer result = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE request_id IN (" + placeholders + ")",
            Integer.class,
            requestIds.toArray());
        return result == null ? 0 : result;
    }

    private long countAuditActions(List<String> actions) {
        String placeholders = String.join(",", actions.stream().map(id -> "?").toList());
        Integer result = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action IN (" + placeholders + ")",
            Integer.class,
            actions.toArray());
        return result == null ? 0 : result;
    }
}
