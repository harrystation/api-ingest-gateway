package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.cleanup.CleanupRun;
import com.harrystation.ingest.cleanup.RetentionCleanupService;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigRow;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.DataCallLogRepository;
import com.harrystation.ingest.data.DataCallLogView;
import com.harrystation.ingest.log.IngestLogRepository;
import com.harrystation.ingest.log.IngestLogResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "MYSQL_STEP7_META_TEST", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
class MySqlStep7IT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataCallLogRepository dataCallLogRepository;

    @Autowired
    private IngestLogRepository ingestLogRepository;

    @Autowired
    private RetentionCleanupService cleanupService;

    @Autowired
    private SystemConfigService configService;

    @MockitoSpyBean
    private AdminAuditService auditService;

    @BeforeEach
    void prepareAdmin() {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
    }

    @Test
    void pagedLogQueriesUseMySqlLimitOffsetAndTimeFilters() {
        Instant now = Instant.now();
        long sourceId = 880011L;
        long apiKeyId = 880012L;
        try {
            for (int i = 0; i < 25; i++) {
                jdbcTemplate.update(
                    "INSERT INTO data_call_log (request_id, data_source_id, status, created_at) "
                        + "VALUES (?, ?, 'SUCCESS', ?)",
                    "mysql-page-" + i,
                    sourceId,
                    Timestamp.from(i < 20 ? now : now.minus(10, ChronoUnit.DAYS)));
            }
            for (int i = 0; i < 3; i++) {
                jdbcTemplate.update(
                    "INSERT INTO ingest_log (api_key_id, request_id, status, created_at) "
                        + "VALUES (?, ?, 'SUCCESS', ?)",
                    apiKeyId,
                    "mysql-legacy-" + i,
                    Timestamp.from(i == 2 ? now.minus(10, ChronoUnit.DAYS) : now));
            }

            PageResponse<DataCallLogView> page = dataCallLogRepository.page(
                2, 20, "createdAt", "desc",
                null, null, sourceId, null, null, null, null, null);
            assertEquals(25, page.total());
            assertEquals(2, page.page());
            assertEquals(5, page.items().size());

            PageResponse<DataCallLogView> recent = dataCallLogRepository.page(
                1, 20, "createdAt", "desc",
                now.minus(1, ChronoUnit.DAYS), null, sourceId, null, null, null, null, null);
            assertEquals(20, recent.total());

            PageResponse<IngestLogResponse> legacy = ingestLogRepository.page(
                1, 20, "createdAt", "desc",
                now.minus(1, ChronoUnit.DAYS), null, apiKeyId, null, null, null);
            assertEquals(2, legacy.total());
        } finally {
            jdbcTemplate.update("DELETE FROM data_call_log WHERE data_source_id = ?", sourceId);
            jdbcTemplate.update("DELETE FROM ingest_log WHERE api_key_id = ?", apiKeyId);
        }
    }

    @Test
    void cleanupDeletesOnlyExpiredMetadataRowsAndLeavesTargetBusinessTables() throws Exception {
        String targetSchema = "gateway_step7_target_" + UUID.randomUUID().toString().replace("-", "");
        String adminUrl = mySqlUrl(null);
        try (Connection admin = DriverManager.getConnection(
            adminUrl, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"))) {
            try (Statement statement = admin.createStatement()) {
                statement.execute("CREATE DATABASE `" + targetSchema + "`");
            }
            try {
                String targetUrl = mySqlUrl(targetSchema);
                try (Connection target = DriverManager.getConnection(
                    targetUrl, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
                     Statement statement = target.createStatement()) {
                    statement.execute("CREATE TABLE BUSINESS_ROW (ID BIGINT PRIMARY KEY, NAME VARCHAR(32))");
                    statement.execute("INSERT INTO BUSINESS_ROW (ID, NAME) VALUES (1, 'keep-me')");
                }
                Instant now = Instant.now();
                jdbcTemplate.update(
                    "INSERT INTO data_call_log (request_id, data_source_id, status, created_at) "
                        + "VALUES ('mysql-clean-old', 880021, 'SUCCESS', ?)",
                    Timestamp.from(now.minus(31, ChronoUnit.DAYS)));
                jdbcTemplate.update(
                    "INSERT INTO data_call_log (request_id, data_source_id, status, created_at) "
                        + "VALUES ('mysql-clean-recent', 880021, 'SUCCESS', ?)",
                    Timestamp.from(now));
                jdbcTemplate.update(
                    "INSERT INTO ingest_log (api_key_id, request_id, status, created_at) "
                        + "VALUES (880022, 'mysql-clean-old', 'SUCCESS', ?)",
                    Timestamp.from(now.minus(31, ChronoUnit.DAYS)));
                jdbcTemplate.update(
                    "INSERT INTO ingest_log (api_key_id, request_id, status, created_at) "
                        + "VALUES (880022, 'mysql-clean-recent', 'SUCCESS', ?)",
                    Timestamp.from(now));
                jdbcTemplate.update(
                    "INSERT INTO admin_audit_log (actor_username, action, object_type, result, created_at) "
                        + "VALUES ('test', 'STEP7_MYSQL_OLD_AUDIT', 'test', 'SUCCESS', ?)",
                    Timestamp.from(now.minus(91, ChronoUnit.DAYS)));
                jdbcTemplate.update(
                    "INSERT INTO admin_audit_log (actor_username, action, object_type, result, created_at) "
                        + "VALUES ('test', 'STEP7_MYSQL_RECENT_AUDIT', 'test', 'SUCCESS', ?)",
                    Timestamp.from(now));
                jdbcTemplate.update(
                    "INSERT INTO cleanup_run (task_code, started_at, finished_at, deleted_rows, status) "
                        + "VALUES ('STEP7_MYSQL_OLD_HISTORY', ?, ?, 0, 'SUCCESS')",
                    Timestamp.from(now.minus(366, ChronoUnit.DAYS)),
                    Timestamp.from(now.minus(366, ChronoUnit.DAYS)));
                jdbcTemplate.update(
                    "INSERT INTO cleanup_run (task_code, started_at, finished_at, deleted_rows, status) "
                        + "VALUES ('STEP7_MYSQL_RECENT_HISTORY', ?, ?, 0, 'SUCCESS')",
                    Timestamp.from(now),
                    Timestamp.from(now));

                List<CleanupRun> runs = cleanupService.runAll();
                assertEquals(4, runs.size());
                assertTrue(runs.stream().allMatch(run -> "SUCCESS".equals(run.status())));

                assertEquals(0, count("data_call_log", "request_id = 'mysql-clean-old'"));
                assertEquals(1, count("data_call_log", "request_id = 'mysql-clean-recent'"));
                assertEquals(0, count("ingest_log", "request_id = 'mysql-clean-old'"));
                assertEquals(1, count("ingest_log", "request_id = 'mysql-clean-recent'"));
                assertEquals(0, count("admin_audit_log", "action = 'STEP7_MYSQL_OLD_AUDIT'"));
                assertEquals(1, count("admin_audit_log", "action = 'STEP7_MYSQL_RECENT_AUDIT'"));
                assertEquals(0, count("cleanup_run", "task_code = 'STEP7_MYSQL_OLD_HISTORY'"));
                assertEquals(1, count("cleanup_run", "task_code = 'STEP7_MYSQL_RECENT_HISTORY'"));

                try (Connection target = DriverManager.getConnection(
                    targetUrl, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
                     Statement statement = target.createStatement();
                     var result = statement.executeQuery("SELECT COUNT(*) FROM BUSINESS_ROW WHERE NAME = 'keep-me'")) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                } finally {
                    jdbcTemplate.update("DELETE FROM data_call_log WHERE data_source_id = 880021");
                    jdbcTemplate.update("DELETE FROM ingest_log WHERE api_key_id = 880022");
                    jdbcTemplate.update("DELETE FROM admin_audit_log WHERE action LIKE 'STEP7_MYSQL_%'");
                    jdbcTemplate.update("DELETE FROM cleanup_run WHERE task_code LIKE 'STEP7_MYSQL_%'");
                }
            } finally {
                try (Connection cleanupAdmin = DriverManager.getConnection(
                    adminUrl, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
                     Statement statement = cleanupAdmin.createStatement()) {
                    statement.execute("DROP DATABASE IF EXISTS `" + targetSchema + "`");
                }
            }
        }
    }

    @Test
    void successAndFailedAuditRowsFollowMySqlTransactions() throws Exception {
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        SystemConfigRow original = setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
        doThrow(new RuntimeException("simulated mysql audit failure"))
            .when(auditService).recordSuccess(anyString(), anyString(), any(), anyString());
        try {
            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(settingsBody(original, "9")))
                .andExpect(status().isInternalServerError());
            assertEquals(original.value(), setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).value());
            assertEquals(original.version(), setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).version());
            Integer failed = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND result = 'FAILED'",
                Integer.class,
                "PUT /api/admin/settings");
            assertTrue(failed != null && failed > 0);

            reset(auditService);
            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(settingsBody(setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES), "10")))
                .andExpect(status().isOk());
            assertEquals("10", setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).value());
            Integer success = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND result = 'SUCCESS'",
                Integer.class,
                "SETTINGS_UPDATE");
            assertTrue(success != null && success > 0);
        } finally {
            reset(auditService);
            configService.updateValues(
                Map.of(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, original.value()),
                "test");
        }
    }

    private SystemConfigRow setting(String key) {
        return configService.list().stream()
            .filter(row -> row.key().equals(key))
            .findFirst()
            .orElseThrow();
    }

    private String settingsBody(SystemConfigRow row, String value) throws Exception {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("key", row.key());
        change.put("value", value);
        change.put("version", row.version());
        return objectMapper.writeValueAsString(Map.of(
            "version", configService.settingsVersion(),
            "changes", List.of(change)));
    }

    private int count(String table, String where) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM " + table + " WHERE " + where,
            Integer.class);
        return count == null ? 0 : count;
    }

    private static String mySqlUrl(String schema) {
        String host = System.getenv("MYSQL_HOST");
        String port = System.getenv("MYSQL_PORT");
        String database = schema == null ? "" : schema;
        return "jdbc:mysql://" + host + ":" + port + "/" + database
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }
}
