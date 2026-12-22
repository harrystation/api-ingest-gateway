package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class Step7AuditRedactionTests {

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
    void userAndPasswordAuditUseSafeSummaries() throws Exception {
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        String username = "audit-user-" + UUID.randomUUID().toString().substring(0, 8);
        String password = "SecretPassword-9!";
        String newPassword = "AnotherPassword-9!";
        MvcResult created = mockMvc.perform(post("/api/admin/users")
                .header("Authorization", admin.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "username", username,
                    "password", password,
                    "role", "USER",
                    "enabled", true))))
            .andExpect(status().isOk())
            .andReturn();
        String userId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
        try {
            JsonNode createdAudit = audit(admin, "USER_CREATE", userId);
            assertTrue(createdAudit.size() > 0);
            String summary = createdAudit.get(0).get("summary").asText();
            assertTrue(summary.contains(username));
            assertFalse(summary.contains(password));

            mockMvc.perform(post("/api/admin/users/{id}/reset-password", userId)
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of("newPassword", newPassword))))
                .andExpect(status().isOk());
            JsonNode resetAudit = audit(admin, "PASSWORD_RESET", userId);
            assertTrue(resetAudit.size() > 0);
            assertEquals("密码已修改", resetAudit.get(0).get("summary").asText());
            assertFalse(resetAudit.get(0).get("summary").asText().contains(newPassword));
        } finally {
            jdbcTemplate.update("DELETE FROM sys_user WHERE username = ?", username);
        }
    }

    @Test
    void dataSourceTokenAndDriverAuditsDoNotExposeCredentialsOrRawSecrets() throws Exception {
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String tableName = "AUDIT_T_" + suffix.toUpperCase();
        String targetUrl = "jdbc:h2:mem:step7_audit_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String dataSourceName = "audit-ds-" + suffix;
        String dataSourcePassword = "DataSourcePassword-9!";
        Long driverId = jdbcTemplate.queryForObject(
            "SELECT id FROM jdbc_driver WHERE code = 'h2'", Long.class);
        assertNotNull(driverId);
        try (Connection connection = DriverManager.getConnection(targetUrl, "sa", dataSourcePassword);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE " + tableName + " (ID BIGINT PRIMARY KEY)");
        }

        String dataSourceId = null;
        String tokenId = null;
        String uploadedDriverId = null;
        try {
            MvcResult createdDataSource = mockMvc.perform(post("/api/admin/datasources")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.ofEntries(
                        Map.entry("name", dataSourceName),
                        Map.entry("driverId", driverId),
                        Map.entry("jdbcUrl", targetUrl),
                        Map.entry("username", "sa"),
                        Map.entry("password", dataSourcePassword),
                        Map.entry("writePolicy", "REQUIRE_TRANSACTION"),
                        Map.entry("poolMax", 5),
                        Map.entry("poolMin", 0),
                        Map.entry("maxConcurrency", 5),
                        Map.entry("connectionTimeoutMs", 3000),
                        Map.entry("enabled", true)))))
                .andExpect(status().isOk())
                .andReturn();
            dataSourceId = objectMapper.readTree(createdDataSource.getResponse().getContentAsString())
                .get("id").asText();
            assertFalse(createdDataSource.getResponse().getContentAsString().contains(dataSourcePassword));
            JsonNode dataSourceAudit = audit(admin, "DATASOURCE_CREATE", dataSourceId);
            assertTrue(dataSourceAudit.size() > 0);
            String dataSourceSummary = dataSourceAudit.get(0).get("summary").asText();
            assertTrue(dataSourceSummary.contains(dataSourceName));
            assertFalse(dataSourceSummary.contains(dataSourcePassword));
            assertFalse(dataSourceSummary.contains(targetUrl));

            MvcResult tables = mockMvc.perform(get("/api/admin/datasources/{id}/tables", dataSourceId)
                    .header("Authorization", admin.bearer()))
                .andReturn();
            assertEquals(
                200,
                tables.getResponse().getStatus(),
                tables.getResponse().getContentAsString());
            JsonNode tableRows = objectMapper.readTree(tables.getResponse().getContentAsString()).get("tables");
            JsonNode selected = null;
            for (JsonNode table : tableRows) {
                if (tableName.equals(table.get("table").asText())) {
                    selected = table;
                    break;
                }
            }
            assertNotNull(selected);
            Map<String, Object> identity = new java.util.LinkedHashMap<>();
            identity.put("catalog", selected.get("catalog").isNull() ? null : selected.get("catalog").asText());
            identity.put("schema", selected.get("schema").isNull() ? null : selected.get("schema").asText());
            identity.put("table", selected.get("table").asText());
            MvcResult tokenResult = mockMvc.perform(post("/api/admin/tokens")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(Map.of(
                        "name", "audit-token-" + suffix,
                        "dataSourceId", Long.parseLong(dataSourceId),
                        "inputPluginCode", "json",
                        "allowedTables", List.of(identity),
                        "allowedOperations", List.of("INSERT"),
                        "enabled", true))))
                .andExpect(status().isOk())
                .andReturn();
            JsonNode tokenBody = objectMapper.readTree(tokenResult.getResponse().getContentAsString());
            String rawToken = tokenBody.get("token").asText();
            String tokenPrefix = tokenBody.get("tokenInfo").get("tokenPrefix").asText();
            tokenId = tokenBody.get("tokenInfo").get("id").asText();
            JsonNode tokenAudit = audit(admin, "TOKEN_CREATE", tokenId);
            assertTrue(tokenAudit.size() > 0);
            String tokenSummary = tokenAudit.get(0).get("summary").asText();
            assertTrue(tokenSummary.contains(tokenPrefix));
            assertFalse(tokenSummary.contains(rawToken));

            Path h2Jar = Path.of(org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            MockMultipartFile jar = new MockMultipartFile(
                "file",
                "audit-h2.jar",
                "application/java-archive",
                Files.readAllBytes(h2Jar));
            MvcResult upload = mockMvc.perform(multipart("/api/admin/jdbc-drivers/upload")
                    .file(jar)
                    .param("code", "audit" + suffix)
                    .param("name", "audit-driver-" + suffix)
                    .param("driverClass", "org.h2.Driver")
                    .header("Authorization", admin.bearer()))
                .andExpect(status().isOk())
                .andReturn();
            uploadedDriverId = objectMapper.readTree(upload.getResponse().getContentAsString()).get("id").asText();
            JsonNode driverAudit = audit(admin, "DRIVER_UPLOAD", uploadedDriverId);
            assertTrue(driverAudit.size() > 0);
            String driverSummary = driverAudit.get(0).get("summary").asText();
            assertTrue(driverSummary.contains("audit" + suffix));
            assertFalse(driverSummary.contains(h2Jar.toString()));
        } finally {
            if (tokenId != null) {
                mockMvc.perform(delete("/api/admin/tokens/{id}", tokenId)
                    .header("Authorization", admin.bearer()));
                jdbcTemplate.update("DELETE FROM api_token WHERE id = ?", Long.parseLong(tokenId));
            }
            if (dataSourceId != null) {
                mockMvc.perform(delete("/api/admin/datasources/{id}", dataSourceId)
                    .header("Authorization", admin.bearer()));
            }
            if (uploadedDriverId != null) {
                mockMvc.perform(delete("/api/admin/jdbc-drivers/{id}", uploadedDriverId)
                    .header("Authorization", admin.bearer()));
            }
        }
    }

    private JsonNode audit(
        AuthTestSupport.Session admin,
        String action,
        String objectId
    ) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/admin/audit-logs")
                .header("Authorization", admin.bearer())
                .param("page", "1")
                .param("pageSize", "20")
                .param("sort", "createdAt")
                .param("direction", "desc")
                .param("action", action)
                .param("objectId", objectId))
            .andExpect(status().isOk())
            .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("items");
    }
}
