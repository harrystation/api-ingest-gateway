package com.harrystation.ingest.grant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DataSourceGrantAuditTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private UserService userService;

    @MockitoSpyBean
    private AdminAuditService auditService;

    private String adminToken;

    @BeforeEach
    void prepare() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
        reset(auditService);
    }

    @Test
    void auditFailureRollsBackCreateUpdateAndRevoke() throws Exception {
        Fixture fixture = fixture();
        doThrow(new RuntimeException("simulated audit failure"))
            .when(auditService).recordSuccess(anyString(), anyString(), any(), anyString());

        mockMvc.perform(post(grantPath(fixture.user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createBody(fixture))))
            .andExpect(status().isInternalServerError());
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant WHERE user_id = ? AND data_source_id = ?",
            fixture.user.id(), fixture.dataSourceId));
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            fixture.user.id(), fixture.dataSourceId));
        assertTrue(count("SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND result = ?",
            "POST " + grantPath(fixture.user.id()), "FAILED") > 0);

        reset(auditService);
        MvcResult created = mockMvc.perform(post(grantPath(fixture.user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createBody(fixture))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        doThrow(new RuntimeException("simulated audit failure"))
            .when(auditService).recordSuccess(anyString(), anyString(), any(), anyString());
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "allowedTables", List.of(table()),
                    "allowedOperations", List.of("SELECT"),
                    "allowTableInfo", true,
                    "version", 0))))
            .andExpect(status().isInternalServerError());
        assertEquals(0L, jdbcTemplate.queryForObject(
            "SELECT version FROM data_source_grant WHERE id = ?", Long.class, grantId));
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE grant_id = ?", grantId));

        doThrow(new RuntimeException("simulated audit failure"))
            .when(auditService).recordSuccess(anyString(), anyString(), any(), anyString());
        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0}"))
            .andExpect(status().isInternalServerError());
        assertEquals(0L, jdbcTemplate.queryForObject(
            "SELECT version FROM data_source_grant WHERE id = ?", Long.class, grantId));
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant WHERE id = ? AND revoked_at IS NOT NULL", grantId));
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE grant_id = ?", grantId));
    }

    private Fixture fixture() throws Exception {
        String suffix = suffix();
        String url = "jdbc:h2:mem:grant_audit_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS GRANT_A");
            statement.execute("CREATE TABLE GRANT_A.ITEM (ID BIGINT PRIMARY KEY)");
        }
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "grant-audit-ds-" + suffix,
            driverRepository.findByCode("h2").orElseThrow().id(),
            url,
            "sa",
            "",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            true,
            List.of(DataOperation.SELECT),
            true));
        UserRecord user = userService.create(
            "grant-audit-user-" + suffix, "Password123!", "USER", true);
        return new Fixture(Long.parseLong(dataSource.id()), user);
    }

    private static Map<String, Object> createBody(Fixture fixture) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dataSourceId", fixture.dataSourceId);
        body.put("allowedTables", List.of(table()));
        body.put("allowedOperations", List.of("SELECT"));
        body.put("allowTableInfo", true);
        return body;
    }

    private static Map<String, Object> table() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("catalog", null);
        value.put("schema", "GRANT_A");
        value.put("table", "ITEM");
        return value;
    }

    private static String grantPath(long userId) {
        return "/api/admin/users/" + userId + "/data-source-grants";
    }

    private String bearer() {
        return "Bearer " + adminToken;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private record Fixture(long dataSourceId, UserRecord user) {
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }
}
