package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigRow;
import com.harrystation.ingest.config.SystemConfigService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class Step7AuditTransactionTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SystemConfigService configService;

    @MockitoSpyBean
    private AdminAuditService auditService;

    @BeforeEach
    void prepareAdmin() {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
    }

    @Test
    void failedSuccessAuditRollsBackSettingsAndRecordsFailureSeparately() throws Exception {
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        SystemConfigRow original = setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
        doThrow(new RuntimeException("simulated audit failure"))
            .when(auditService).recordSuccess(anyString(), anyString(), any(), anyString());
        try {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("key", ConfigKeys.AUTH_LOGIN_MAX_FAILURES);
            change.put("value", "9");
            change.put("version", original.version());
            String body = objectMapper.writeValueAsString(Map.of(
                "version", configService.settingsVersion(),
                "changes", List.of(change)));

            mockMvc.perform(put("/api/admin/settings")
                    .header("Authorization", admin.bearer())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
                .andExpect(status().isInternalServerError());

            assertEquals(original.value(), setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).value());
            assertEquals(
                original.version(),
                setting(ConfigKeys.AUTH_LOGIN_MAX_FAILURES).version());

            Integer failedAudits = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND result = ?",
                Integer.class,
                "PUT /api/admin/settings",
                "FAILED");
            assertTrue(failedAudits != null && failedAudits > 0);
        } finally {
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
}
