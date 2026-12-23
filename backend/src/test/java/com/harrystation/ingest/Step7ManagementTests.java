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

    @Autowired
    private com.harrystation.ingest.config.AdminSettingsService adminSettings;
    @Autowired
    private com.harrystation.ingest.driver.JdbcDriverService driverService;

    @Test
    void driverDirectoryRemainsStartupValueUntilRestart() {
        String key=ConfigKeys.STORAGE_JDBC_DIR;
        String original=configService.getString(key,"plugins/jdbc");
        String active=driverService.activeDriverDirectory();
        String pending="plugins/review-pending-"+UUID.randomUUID();
        try {
            configService.updateValues(Map.of(key,pending),"review");
            var item=adminSettings.list().items().stream().filter(row -> key.equals(row.key())).findFirst().orElseThrow();
            assertEquals(pending,item.value());
            assertEquals(active,item.effectiveValue());
            assertTrue(item.pendingRestart());
            assertEquals(active,driverService.activeDriverDirectory());
        } finally {configService.updateValues(Map.of(key,original),"review-restore");}
    }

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
            assertEquals("7", row.get("effectiveValue").asText());
            assertFalse(row.get("pendingRestart").asBoolean());
            assertEquals(original.version() + 1, row.get("version").asLong());
            assertEquals(7, configService.getInt(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, 5));

            MvcResult audits = mockMvc.perform(get("/api/admin/audit-logs")
                    .header("Authorization", admin.bearer())
                    .param("actor", "admin")
                    .param("action", "SETTINGS_UPDATE")
                    .param("result", "SUCCESS"))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode auditRows = pagedItems(objectMapper.readTree(
                audits.getResponse().getContentAsString()));
            assertTrue(auditRows.size() > 0);
            JsonNode latest = auditRows.get(0);
            assertEquals("settings", latest.get("objectType").asText());
            assertEquals("SUCCESS", latest.get("result").asText());
            assertEquals("keys=auth.login.max-failures", latest.get("summary").asText());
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
            JsonNode auditRows = pagedItems(objectMapper.readTree(
                audits.getResponse().getContentAsString()));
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
    void managementListEndpointsUseBoundedPagingEnvelopes() throws Exception {
        AuthTestSupport.Session admin = admin();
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
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.total").isNumber());
        }
    }

    @Test
    void dataCallLogPageSupportsTimeFilterAndRejectsUnregisteredSort() throws Exception {
        AuthTestSupport.Session admin = admin();
        long sourceId = 987654L;
        Instant now = Instant.now();
        try {
            for (int i = 0; i < 25; i++) {
                jdbcTemplate.update(
                    "INSERT INTO data_call_log (request_id, data_source_id, status, created_at) "
                        + "VALUES (?, ?, 'SUCCESS', ?)",
                    "step7-page-" + i,
                    sourceId,
                    Timestamp.from(i < 20 ? now : now.minus(10, ChronoUnit.DAYS)));
            }
            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("dataSourceId", Long.toString(sourceId))
                    .param("page", "2")
                    .param("pageSize", "20")
                    .param("sort", "createdAt")
                    .param("direction", "desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(25))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.pageSize").value(20))
                .andExpect(jsonPath("$.items.length()").value(5));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("dataSourceId", Long.toString(sourceId))
                    .param("from", now.minus(1, ChronoUnit.DAYS).toString())
                    .param("pageSize", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(20));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("dataSourceId", Long.toString(sourceId))
                    .param("pageSize", "1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pageSize").value(100));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("sort", "drop table"))
                .andExpect(status().isBadRequest());
        } finally {
            jdbcTemplate.update(
                "DELETE FROM data_call_log WHERE data_source_id = ?",
                sourceId);
        }
    }

    @Test
    void legacyLogPageFiltersByApiKeyStatusAndTimeWhileArrayCompatibilityRemains() throws Exception {
        AuthTestSupport.Session admin = admin();
        long apiKeyId = 776655L;
        Instant now = Instant.now();
        try {
            for (int i = 0; i < 3; i++) {
                jdbcTemplate.update(
                    "INSERT INTO ingest_log (api_key_id, request_id, status, created_at) VALUES (?, ?, ?, ?)",
                    apiKeyId,
                    "step7-legacy-" + i,
                    i == 2 ? "FAILED" : "SUCCESS",
                    Timestamp.from(i == 1 ? now.minus(10, ChronoUnit.DAYS) : now));
            }
            mockMvc.perform(get("/api/admin/logs/page")
                    .header("Authorization", admin.bearer())
                    .param("apiKeyId", Long.toString(apiKeyId))
                    .param("status", "SUCCESS"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].apiKeyId").value(apiKeyId));

            mockMvc.perform(get("/api/admin/logs/page")
                    .header("Authorization", admin.bearer())
                    .param("apiKeyId", Long.toString(apiKeyId))
                    .param("from", now.minus(1, ChronoUnit.DAYS).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));

            mockMvc.perform(get("/api/admin/logs")
                    .header("Authorization", admin.bearer())
                    .param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        } finally {
            jdbcTemplate.update("DELETE FROM ingest_log WHERE api_key_id = ?", apiKeyId);
        }
    }

    @Test
    void restartOnlySettingReportsEffectiveValueAndPendingRestart() throws Exception {
        AuthTestSupport.Session admin = admin();
        int original = configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, 100);
        int target = original == 100 ? 50 : 100;
        try {
            MvcResult update = mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, Integer.toString(target),
                        setting(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY).version())))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode row = settingRow(
                objectMapper.readTree(update.getResponse().getContentAsString()),
                ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY);
            assertEquals(Integer.toString(target), row.get("value").asText());
            assertEquals(Integer.toString(original), row.get("effectiveValue").asText());
            assertTrue(row.get("restartRequired").asBoolean());
            assertTrue(row.get("pendingRestart").asBoolean());

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, Integer.toString(original),
                        setting(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY).version())))
                .andExpect(status().isOk());
            assertEquals(original, configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, 100));
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, Integer.toString(original)),
                "test");
        }
    }

    @Test
    void settingsGlobalVersionConflictRejectsSecondAdmin() throws Exception {
        AuthTestSupport.Session admin = admin();
        long oldGlobalVersion = configService.settingsVersion();
        SystemConfigRow original = setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
        SystemConfigRow lockRow = setting(ConfigKeys.AUTH_LOGIN_LOCK_MINUTES);
        try {
            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBody(
                        ConfigKeys.AUTH_LOGIN_MAX_FAILURES, "7", original.version())))
                .andExpect(status().isOk());

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateBodyWithVersion(
                        oldGlobalVersion,
                        ConfigKeys.AUTH_LOGIN_LOCK_MINUTES, "20", lockRow.version())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
            assertEquals(lockRow.value(), setting(ConfigKeys.AUTH_LOGIN_LOCK_MINUTES).value());
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, original.value()),
                "test");
        }
    }

    @org.junit.jupiter.api.RepeatedTest(20)
    void concurrentSettingsUpdatesCannotCommitInvalidCombination() throws Exception {
        AuthTestSupport.Session admin = admin();
        int originalQueue = configService.getInt(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, 30);
        int originalBudget = configService.getInt(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, 15);
        int originalAsync = configService.getInt(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, 50);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "20",
                    ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "10",
                    ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, "50"),
                "test");
            long globalVersion = configService.settingsVersion();
            String queueBody = updateBodyWithVersion(
                globalVersion,
                ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "30",
                setting(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS).version());
            String budgetBody = updateBodyWithVersion(
                globalVersion,
                ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "20",
                setting(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS).version());
            var start = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Integer> queueCall = () -> {
                start.await();
                return mockMvc.perform(put("/api/admin/settings")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(queueBody))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            };
            java.util.concurrent.Callable<Integer> budgetCall = () -> {
                start.await();
                return mockMvc.perform(put("/api/admin/settings")
                        .header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(budgetBody))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            };
            var queueFuture = executor.submit(queueCall);
            var budgetFuture = executor.submit(budgetCall);
            start.countDown();
            int queueStatus = queueFuture.get(10, java.util.concurrent.TimeUnit.SECONDS);
            int budgetStatus = budgetFuture.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, (queueStatus == 200 ? 1 : 0) + (budgetStatus == 200 ? 1 : 0));
            assertTrue(
                (queueStatus == 200 && budgetStatus == 409)
                    || (budgetStatus == 200 && queueStatus == 409));
            int finalQueue = Integer.parseInt(
                setting(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS).value());
            int finalBudget = Integer.parseInt(
                setting(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS).value());
            assertTrue(finalQueue + finalBudget + 5 <= 50);
        } finally {
            executor.shutdownNow();
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, Integer.toString(originalQueue),
                    ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, Integer.toString(originalBudget),
                    ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, Integer.toString(originalAsync)),
                "test");
        }
    }

    @Test
    void newManagementEndpointsRejectUnauthenticatedUserAndFirstLoginAdmin() throws Exception {
        List<String> paths = List.of(
            "/api/admin/settings",
            "/api/admin/runtime",
            "/api/admin/data-call-logs",
            "/api/admin/audit-logs",
            "/api/admin/cleanup-runs");
        for (String path : paths) {
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
        }

        AuthTestSupport.Session admin = admin();
        String username = "step7-user-" + UUID.randomUUID().toString().substring(0, 8);
        MvcResult created = mockMvc.perform(post("/api/admin/users")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "username", username,
                    "password", "UserPassword-9!",
                    "role", "USER",
                    "enabled", true))))
            .andExpect(status().isOk())
            .andReturn();
        String userId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
        try {
            jdbcTemplate.update(
                "UPDATE sys_user SET must_change_password = FALSE WHERE id = ?",
                Long.parseLong(userId));
            AuthTestSupport.Session user = AuthTestSupport.login(
                mockMvc, objectMapper, username, "UserPassword-9!");
            for (String path : paths) {
                mockMvc.perform(get(path).header("Authorization", user.bearer()))
                    .andExpect(status().isForbidden());
            }

            jdbcTemplate.update(
                "UPDATE sys_user SET must_change_password = TRUE WHERE username = 'admin'");
            AuthTestSupport.Session firstLogin = AuthTestSupport.login(
                mockMvc, objectMapper, "admin", "admin");
            mockMvc.perform(get("/api/admin/settings").header("Authorization", firstLogin.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        } finally {
            jdbcTemplate.update(
                "UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
            jdbcTemplate.update("DELETE FROM sys_user WHERE username = ?", username);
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
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].requestId").value(requestId))
                .andExpect(jsonPath("$.items[0].operation").value("SELECT"))
                .andExpect(jsonPath("$.items[0].tableName").value("AI_SCORE"))
                .andExpect(jsonPath("$.items[0].tokenId").value(11));

            mockMvc.perform(get("/api/admin/data-call-logs")
                    .header("Authorization", admin.bearer())
                    .param("page", "1")
                    .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.pageSize").value(1));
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
            jdbcTemplate.update(
                "INSERT INTO cleanup_run (task_code, started_at, finished_at, deleted_rows, status) "
                    + "VALUES ('STEP7_OLD_HISTORY', ?, ?, 0, 'SUCCESS')",
                Timestamp.from(now.minus(366, ChronoUnit.DAYS)),
                Timestamp.from(now.minus(366, ChronoUnit.DAYS)));
            jdbcTemplate.update(
                "INSERT INTO cleanup_run (task_code, started_at, finished_at, deleted_rows, status) "
                    + "VALUES ('STEP7_RECENT_HISTORY', ?, ?, 0, 'SUCCESS')",
                Timestamp.from(now),
                Timestamp.from(now));

            MvcResult result = mockMvc.perform(post("/api/admin/cleanup-runs")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode runs = objectMapper.readTree(result.getResponse().getContentAsString());
            assertEquals(4, runs.size());
            for (JsonNode run : runs) {
                assertEquals("SUCCESS", run.get("status").asText());
            }
            assertTrue(count("data_call_log", oldCallIds) == 0);
            assertTrue(count("ingest_log", oldIngestIds) == 0);
            assertTrue(countAuditActions(oldAuditActions) == 0);
            assertTrue(count("data_call_log", recentCallIds) == 1);
            assertTrue(count("ingest_log", recentIngestIds) == 1);
            assertEquals(0, countCleanupHistory("STEP7_OLD_HISTORY"));
            assertEquals(1, countCleanupHistory("STEP7_RECENT_HISTORY"));

            mockMvc.perform(get("/api/admin/cleanup-runs")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].taskCode").exists());
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.CLEANUP_BATCH_SIZE, Integer.toString(originalBatchSize)),
                "test");
            jdbcTemplate.update("DELETE FROM data_call_log WHERE request_id LIKE 'step7-%'");
            jdbcTemplate.update("DELETE FROM ingest_log WHERE request_id LIKE 'step7-%'");
            jdbcTemplate.update("DELETE FROM admin_audit_log WHERE action LIKE 'STEP7_%'");
            jdbcTemplate.update("DELETE FROM cleanup_run WHERE task_code LIKE 'STEP7_%' OR id > ?", maxRunId);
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
        return updateBodyWithVersion(configService.settingsVersion(), triples);
    }

    private String updateBodyWithVersion(long version, Object... triples) throws Exception {
        List<Map<String, Object>> changes = new ArrayList<>();
        for (int i = 0; i < triples.length; i += 3) {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("key", triples[i]);
            change.put("value", triples[i + 1]);
            change.put("version", triples[i + 2]);
            changes.add(change);
        }
        return objectMapper.writeValueAsString(Map.of(
            "version", version,
            "changes", changes));
    }

    private static JsonNode settingRow(JsonNode rows, String key) {
        if (rows != null && rows.has("items")) {
            rows = rows.get("items");
        }
        if (rows == null) {
            return null;
        }
        for (JsonNode row : rows) {
            if (key.equals(row.get("key").asText())) {
                return row;
            }
        }
        return null;
    }

    private static JsonNode pagedItems(JsonNode page) {
        return page != null && page.has("items") ? page.get("items") : page;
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

    private long countCleanupHistory(String taskCode) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM cleanup_run WHERE task_code = ?",
            Integer.class,
            taskCode);
        return count == null ? 0 : count;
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
