package com.harrystation.ingest.grant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DataSourceGrantApiTests {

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

    @Autowired
    private UserRepository userRepository;

    private String adminToken;

    @BeforeEach
    void prepare() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
    }

    @Test
    void grantLifecycleNormalizesPhysicalTablesAndKeepsHistory() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(
            target, List.of(DataOperation.INSERT, DataOperation.SELECT), true);
        UserRecord user = createUser("grant-user-", "USER", true);

        Map<String, Object> request = grantBody(
            dataSource.id(),
            List.of(table("grant_a", "item")),
            List.of("SELECT"),
            true);
        MvcResult createdResult = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(request)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(Long.toString(user.id())))
            .andExpect(jsonPath("$.username").value(user.username()))
            .andExpect(jsonPath("$.userId").isString())
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(true))
            .andExpect(jsonPath("$.allowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.version").value(0))
            .andExpect(jsonPath("$.revoked").value(false))
            .andExpect(jsonPath("$.allowedTables[0].schema").value("GRANT_A"))
            .andExpect(jsonPath("$.allowedTables[0].table").value("ITEM"))
            .andReturn();
        JsonNode grant = objectMapper.readTree(createdResult.getResponse().getContentAsString());
        long grantId = Long.parseLong(grant.get("id").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            user.id(), dataSource.id()));
        assertEquals(1, count("SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND object_id = ? AND result = ?",
            "DATA_SOURCE_GRANT_CREATE", Long.toString(grantId), "SUCCESS"));

        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(Long.toString(grantId)));

        mockMvc.perform(get(grantPath(user.id()))
                .param("status", "active")
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1));

        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_B", "ITEM")), List.of("SELECT"), true))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ALREADY_EXISTS"));

        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateBody(
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("INSERT"),
                    false,
                    0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(1))
            .andExpect(jsonPath("$.allowTableInfo").value(false))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false))
            .andExpect(jsonPath("$.allowedOperations[0]").value("INSERT"));

        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateBody(
                    List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false, 0))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true))
            .andExpect(jsonPath("$.version").value(2))
            .andExpect(jsonPath("$.revokedAt").isString());
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            user.id(), dataSource.id()));
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant WHERE id = ? AND revoked_at IS NOT NULL", grantId));

        mockMvc.perform(get(grantPath(user.id()))
                .param("status", "active")
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(0));
        mockMvc.perform(get(grantPath(user.id()))
                .param("status", "all")
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1));

        MvcResult reauthorized = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(0))
            .andReturn();
        long newId = objectMapper.readTree(reauthorized.getResponse().getContentAsString()).get("id").asLong();
        assertTrue(newId > grantId);
        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":2}"))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("GRANT_REVOKED"));

        UserRecord admin = userRepository.findByUsername("admin").orElseThrow();
        updateGrantAfterPromotion(user, admin, newId);
        mockMvc.perform(get("/api/admin/data-source-grants/" + newId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(1))
            .andExpect(jsonPath("$.username").value(user.username()));
    }

    @Test
    void grantValidationCoversScopeRoleTableAndDataSourceDisabled() throws Exception {
        Target target = createTarget();
        DataSourceResponse scoped = createDataSource(target, List.of(DataOperation.SELECT), false);
        UserRecord user = createUser("grant-validate-", "USER", true);

        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of("UPDATE"), false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of(), true))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of(), false))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "NO_SUCH_TABLE")), List.of("SELECT"), false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        Map<String, Object> tableWithoutSchema = new LinkedHashMap<>();
        tableWithoutSchema.put("table", "ITEM");
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(tableWithoutSchema), List.of("SELECT"), false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(),
                    List.of(table("GRANT_A", "ITEM"), table("grant_a", "item")),
                    List.of("SELECT"),
                    false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT", "SELECT"), false))))
            .andExpect(status().isBadRequest());

        UserRecord admin = userRepository.findByUsername("admin").orElseThrow();
        mockMvc.perform(post(grantPath(admin.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        mockMvc.perform(post(grantPath(999_999_999L))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isNotFound());
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    "999999999", List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isNotFound());

        UserRecord disabledUser = createUser("grant-disabled-", "USER", false);
        mockMvc.perform(post(grantPath(disabledUser.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    scoped.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isOk());

        UserRecord disabledTarget = createUser("grant-disabled-ds-", "USER", true);
        DataSourceResponse disabled = createDataSource(target, List.of(DataOperation.SELECT), false);
        dataSourceService.update(Long.parseLong(disabled.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null, null, false));
        mockMvc.perform(post(grantPath(disabledTarget.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    disabled.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("DATASOURCE_DISABLED"));

        DataSourceResponse tableInfoOnly = createDataSource(target, List.of(), true);
        UserRecord tableInfoUser = createUser("grant-tableinfo-", "USER", true);
        mockMvc.perform(post(grantPath(tableInfoUser.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    tableInfoOnly.id(), List.of(table("GRANT_A", "ITEM")), List.of(), true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(0))
            .andExpect(jsonPath("$.allowTableInfo").value(true));

        DataSourceResponse crossSchema = createDataSource(target, List.of(DataOperation.SELECT), false);
        UserRecord crossUser = createUser("grant-cross-schema-", "USER", true);
        mockMvc.perform(post(grantPath(crossUser.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    crossSchema.id(), List.of(table("GRANT_B", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTables[0].schema").value("GRANT_B"));
    }

    @Test
    void effectiveCapabilitiesFollowDataSourceAndDeleteIsBlockedByGrantHistory() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(
            target, List.of(DataOperation.SELECT, DataOperation.INSERT), true);
        UserRecord user = createUser("grant-effective-", "USER", true);
        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT", "INSERT"), true))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null, null, null,
            List.of(DataOperation.INSERT), false));
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(2))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(1))
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));

        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0}"))
            .andExpect(status().isOk());
        ApiException delete = assertThrows(
            ApiException.class, () -> dataSourceService.delete(Long.parseLong(dataSource.id())));
        assertEquals("DATASOURCE_IN_USE", delete.getCode());
        assertNotNull(delete.getDetails());
        assertEquals(1L, ((Number) delete.getDetails().get("dataSourceGrants")).longValue());
    }

    @Test
    void compositeForeignKeyRejectsMismatchedCurrentPointer() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(target, List.of(DataOperation.SELECT), false);
        DataSourceResponse otherDataSource = createDataSource(target, List.of(DataOperation.SELECT), false);
        UserRecord user = createUser("grant-composite-", "USER", true);
        UserRecord otherUser = createUser("grant-composite-other-", "USER", true);
        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();
        jdbcTemplate.update("DELETE FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            user.id(), dataSource.id());

        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
            () -> jdbcTemplate.update(
                "INSERT INTO data_source_grant_current (user_id, data_source_id, grant_id) VALUES (?, ?, ?)",
                otherUser.id(), dataSource.id(), grantId));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
            () -> jdbcTemplate.update(
                "INSERT INTO data_source_grant_current (user_id, data_source_id, grant_id) VALUES (?, ?, ?)",
                user.id(), otherDataSource.id(), grantId));
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant_current WHERE grant_id = ?", grantId));
    }

    @Test
    void grantEndpointsEnforceAdminAuthAndDoNotExposeConnectionSecrets() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(target, List.of(DataOperation.SELECT), false);
        UserRecord user = createUser("grant-auth-", "USER", true);
        mockMvc.perform(get(grantPath(user.id())))
            .andExpect(status().isUnauthorized());

        AuthTestSupport.Session userSession = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), "Password123!");
        mockMvc.perform(get(grantPath(user.id()))
                .header("Authorization", userSession.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        UserRecord firstLoginAdmin = createUser("grant-first-login-admin-", "ADMIN", true);
        AuthTestSupport.Session firstLogin = AuthTestSupport.login(
            mockMvc, objectMapper, firstLoginAdmin.username(), "Password123!");
        mockMvc.perform(get(grantPath(user.id()))
                .header("Authorization", firstLogin.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isOk())
            .andReturn();
        String response = created.getResponse().getContentAsString();
        assertFalse(response.contains("jdbc:h2:"));
        assertFalse(response.contains(target.url));
        assertFalse(response.contains("password"));
        assertFalse(response.toLowerCase().contains("token_hash"));
    }

    @Test
    void serverManagedGrantFieldsAreRejected() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(target, List.of(DataOperation.SELECT), false);
        UserRecord user = createUser("grant-managed-", "USER", true);

        Map<String, Object> createWithId = grantBody(
            dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false);
        createWithId.put("id", 999);
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createWithId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant WHERE user_id = ?", user.id()));

        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        Map<String, Object> updateWithOwner = updateBody(
            List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), false, 0);
        updateWithOwner.put("dataSourceId", Long.parseLong(dataSource.id()));
        updateWithOwner.put("userId", user.id());
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateWithOwner)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertEquals(0L, jdbcTemplate.queryForObject(
            "SELECT version FROM data_source_grant WHERE id = ?", Long.class, grantId));

        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0,\"createdBy\":\"client\"}"))
            .andExpect(status().isBadRequest());
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE grant_id = ?", grantId));
    }

    @Test
    void updateOmittedFieldsPreserveWhileExplicitValuesShrink() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(
            target, List.of(DataOperation.INSERT, DataOperation.SELECT), true);
        UserRecord user = createUser("grant-omit-", "USER", true);
        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("INSERT", "SELECT"),
                    true))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        Map<String, Object> omitBoth = new LinkedHashMap<>();
        omitBoth.put("allowedTables", List.of(table("GRANT_A", "ITEM")));
        omitBoth.put("version", 0);
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(omitBoth)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(2))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.version").value(1));

        Map<String, Object> explicitNull = new LinkedHashMap<>();
        explicitNull.put("allowedTables", List.of(table("GRANT_A", "ITEM")));
        explicitNull.put("allowedOperations", null);
        explicitNull.put("allowTableInfo", null);
        explicitNull.put("version", 1);
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(explicitNull)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(2))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.version").value(2));

        Map<String, Object> explicitFalse = new LinkedHashMap<>();
        explicitFalse.put("allowedTables", List.of(table("GRANT_A", "ITEM")));
        explicitFalse.put("allowTableInfo", false);
        explicitFalse.put("version", 2);
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(explicitFalse)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(2))
            .andExpect(jsonPath("$.allowTableInfo").value(false))
            .andExpect(jsonPath("$.version").value(3));

        Map<String, Object> emptyCrud = new LinkedHashMap<>();
        emptyCrud.put("allowedTables", List.of(table("GRANT_A", "ITEM")));
        emptyCrud.put("allowedOperations", List.of());
        emptyCrud.put("allowTableInfo", true);
        emptyCrud.put("version", 3);
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(emptyCrud)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(0))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.version").value(4));

        int successAuditsBefore = count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND object_id = ? AND result = ?",
            "DATA_SOURCE_GRANT_UPDATE", Long.toString(grantId), "SUCCESS");
        Map<String, Object> noAbility = new LinkedHashMap<>();
        noAbility.put("allowedTables", List.of(table("GRANT_A", "ITEM")));
        noAbility.put("allowedOperations", List.of());
        noAbility.put("allowTableInfo", false);
        noAbility.put("version", 4);
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(noAbility)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertEquals(4L, jdbcTemplate.queryForObject(
            "SELECT version FROM data_source_grant WHERE id = ?", Long.class, grantId));
        assertEquals(successAuditsBefore, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND object_id = ? AND result = ?",
            "DATA_SOURCE_GRANT_UPDATE", Long.toString(grantId), "SUCCESS"));
    }

    @Test
    void effectiveCapabilitiesRequireActiveCurrentGrantAndEnabledOwnerAndDataSource() throws Exception {
        Target target = createTarget();
        DataSourceResponse dataSource = createDataSource(
            target, List.of(DataOperation.SELECT, DataOperation.INSERT), true);
        UserRecord user = createUser("grant-effective-active-", "USER", true);
        UserRecord admin = userRepository.findByUsername("admin").orElseThrow();
        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), true))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(true));

        userService.update(user.id(), "USER", false, admin.id());
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false))
            .andExpect(jsonPath("$.revoked").value(false));
        userService.update(user.id(), "USER", true, admin.id());
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(true));

        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null, null, false));
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataSourceEnabled").value(false))
            .andExpect(jsonPath("$.allowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));
        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 1L, null, null, null, null, null, null, true));
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(true));

        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));

        DataSourceResponse otherDataSource = createDataSource(
            target, List.of(DataOperation.SELECT), true);
        UserRecord otherUser = createUser("grant-not-current-", "USER", true);
        MvcResult otherCreated = mockMvc.perform(post(grantPath(otherUser.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    otherDataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of("SELECT"), true))))
            .andExpect(status().isOk())
            .andReturn();
        long otherGrantId = objectMapper.readTree(otherCreated.getResponse().getContentAsString())
            .get("id").asLong();
        jdbcTemplate.update("DELETE FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            otherUser.id(), Long.parseLong(otherDataSource.id()));
        mockMvc.perform(get("/api/admin/data-source-grants/" + otherGrantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(false))
            .andExpect(jsonPath("$.allowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));
    }

    @Test
    void listPaginationAndStatusAreStable() throws Exception {
        Target target = createTarget();
        DataSourceResponse ds1 = createDataSource(target, List.of(DataOperation.SELECT), false);
        DataSourceResponse ds2 = createDataSource(target, List.of(DataOperation.SELECT), false);
        UserRecord user = createUser("grant-page-", "USER", true);
        postGrant(user, ds1, "SELECT");
        postGrant(user, ds2, "SELECT");

        mockMvc.perform(get(grantPath(user.id()))
                .param("page", "1")
                .param("pageSize", "1")
                .param("sort", "createdAt")
                .param("direction", "asc")
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(2))
            .andExpect(jsonPath("$.pageSize").value(1))
            .andExpect(jsonPath("$.totalPages").value(2))
            .andExpect(jsonPath("$.items.length()").value(1));
        mockMvc.perform(get(grantPath(user.id()))
                .param("page", "1")
                .param("pageSize", "1")
                .param("sort", "bogus")
                .header("Authorization", bearer()))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(get(grantPath(user.id()))
                .param("status", "bogus")
                .header("Authorization", bearer()))
            .andExpect(status().isBadRequest());
    }

    private void updateGrantAfterPromotion(UserRecord user, UserRecord admin, long grantId) throws Exception {
        userService.update(user.id(), "ADMIN", true, admin.id());
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateBody(
                    List.of(table("GRANT_A", "ITEM")), List.of("SELECT", "INSERT"), false, 0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(1));
    }

    private void postGrant(UserRecord user, DataSourceResponse dataSource, String operation) throws Exception {
        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSource.id(), List.of(table("GRANT_A", "ITEM")), List.of(operation), false))))
            .andExpect(status().isOk());
    }

    private Target createTarget() throws Exception {
        String suffix = suffix();
        String url = "jdbc:h2:mem:grant_target_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS GRANT_A");
            statement.execute("CREATE SCHEMA IF NOT EXISTS GRANT_B");
            statement.execute("CREATE TABLE GRANT_A.ITEM (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
            statement.execute("CREATE TABLE GRANT_B.ITEM (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
            statement.execute("CREATE TABLE GRANT_A.PATTERN_T (ID BIGINT PRIMARY KEY)");
        }
        return new Target(url);
    }

    private DataSourceResponse createDataSource(Target target, List<DataOperation> operations, boolean tableInfo) {
        return dataSourceService.create(new DataSourceRequest(
            "grant-ds-" + suffix(),
            driverRepository.findByCode("h2").orElseThrow().id(),
            target.url,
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
            operations,
            tableInfo));
    }

    private UserRecord createUser(String prefix, String role, boolean enabled) {
        return userService.create(prefix + suffix(), "Password123!", role, enabled);
    }

    private static Map<String, Object> grantBody(
        String dataSourceId,
        List<Map<String, Object>> tables,
        List<String> operations,
        boolean allowTableInfo
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dataSourceId", Long.parseLong(dataSourceId));
        body.put("allowedTables", tables);
        body.put("allowedOperations", operations);
        body.put("allowTableInfo", allowTableInfo);
        return body;
    }

    private static Map<String, Object> updateBody(
        List<Map<String, Object>> tables,
        List<String> operations,
        boolean allowTableInfo,
        long version
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("allowedTables", tables);
        body.put("allowedOperations", operations);
        body.put("allowTableInfo", allowTableInfo);
        body.put("version", version);
        return body;
    }

    private static Map<String, Object> table(String schema, String table) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("catalog", null);
        value.put("schema", schema);
        value.put("table", table);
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

    private record Target(String url) {
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }
}
