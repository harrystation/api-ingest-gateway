package com.harrystation.ingest.token;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class UserTokenApiTests {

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

    private String adminToken;

    @BeforeEach
    void prepareAdmin() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
    }

    @Test
    void userDataSourceProjectionAndColumnsRequireTableInfo() throws Exception {
        Fixture allowed = fixture(true);
        MvcResult projection = mockMvc.perform(get("/api/me/data-sources")
                .header("Authorization", allowed.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].dataSourceId").value(allowed.dataSourceId()))
            .andExpect(jsonPath("$.items[0].dataSourceName").value(allowed.dataSourceName()))
            .andExpect(jsonPath("$.items[0].grantId").value(Long.toString(allowed.grantId())))
            .andExpect(jsonPath("$.items[0].grantVersion").value(0))
            .andExpect(jsonPath("$.items[0].allowedTables[0].schema").value("GRANT_A"))
            .andExpect(jsonPath("$.items[0].allowedTables[0].table").value("ITEM"))
            .andExpect(jsonPath("$.items[0].allowTableInfo").value(true))
            .andExpect(jsonPath("$.items[0].effectiveAllowTableInfo").value(true))
            .andReturn();
        String projectionBody = projection.getResponse().getContentAsString();
        assertFalse(projectionBody.contains("jdbc:"));
        assertFalse(projectionBody.contains("password"));
        assertFalse(projectionBody.contains("jdbcUrl"));

        mockMvc.perform(get("/api/me/data-sources/" + allowed.dataSourceId() + "/tables")
                .header("Authorization", allowed.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tables.length()").value(1))
            .andExpect(jsonPath("$.tables[0].schema").value("GRANT_A"))
            .andExpect(jsonPath("$.tables[0].table").value("ITEM"));
        mockMvc.perform(get("/api/me/data-sources/" + allowed.dataSourceId() + "/columns")
                .param("schema", "GRANT_A")
                .param("table", "ITEM")
                .header("Authorization", allowed.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.columns.length()").value(2));

        Fixture denied = fixture(false);
        mockMvc.perform(get("/api/me/data-sources/" + denied.dataSourceId() + "/tables")
                .header("Authorization", denied.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tables.length()").value(1));
        mockMvc.perform(get("/api/me/data-sources/" + denied.dataSourceId() + "/columns")
                .param("schema", "GRANT_A")
                .param("table", "ITEM")
                .header("Authorization", denied.userSession().bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void userTokenLifecyclePatchRotateRevokeAndDelete() throws Exception {
        Fixture fixture = fixture(true);
        MvcResult created = createToken(fixture, "order-writer", List.of("INSERT"), true);
        JsonNode token = objectMapper.readTree(created.getResponse().getContentAsString());
        assertTrue(token.get("token").asText().startsWith("igt_"));
        assertEquals("USER", token.get("tokenInfo").get("ownerType").asText());
        assertEquals(Long.toString(fixture.user().id()), token.get("tokenInfo").get("ownerUserId").asText());
        assertEquals(Long.toString(fixture.grantId()), token.get("tokenInfo").get("grantId").asText());
        assertEquals(0, token.get("tokenInfo").get("grantVersion").asLong());
        assertEquals("json", token.get("tokenInfo").get("inputPluginCode").asText());
        assertTrue(token.get("tokenInfo").get("allowTableInfo").asBoolean());
        assertTrue(token.get("tokenInfo").get("effectiveAllowTableInfo").asBoolean());
        long tokenId = token.get("tokenInfo").get("id").asLong();

        mockMvc.perform(get("/api/me/tokens/page")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(Long.toString(tokenId)))
            .andExpect(jsonPath("$.items[0].ownerType").value("USER"));
        mockMvc.perform(get("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("order-writer"));

        mockMvc.perform(put("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"renamed\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("renamed"))
            .andExpect(jsonPath("$.allowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true));

        mockMvc.perform(put("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"allowedOperations\":[],\"allowTableInfo\":true}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations.length()").value(0))
            .andExpect(jsonPath("$.allowTableInfo").value(true));
        mockMvc.perform(put("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"allowedOperations\":[],\"allowTableInfo\":false}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mockMvc.perform(put("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"allowedOperations\":[\"INSERT\"],\"allowTableInfo\":false}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowTableInfo").value(false));

        MvcResult rotated = mockMvc.perform(post("/api/me/tokens/" + tokenId + "/rotate")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode rotatedBody = objectMapper.readTree(rotated.getResponse().getContentAsString());
        assertTrue(rotatedBody.get("token").asText().startsWith("igt_"));
        long newId = rotatedBody.get("tokenInfo").get("id").asLong();
        assertEquals("USER", rotatedBody.get("tokenInfo").get("ownerType").asText());
        assertEquals(fixture.grantId(), rotatedBody.get("tokenInfo").get("grantId").asLong());
        mockMvc.perform(get("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true));

        mockMvc.perform(post("/api/me/tokens/" + newId + "/revoke")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/me/tokens/" + newId + "/delete")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/me/tokens/" + newId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isNotFound());
        assertEquals(1, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'TOKEN_CREATE' AND actor_username = ?",
            Integer.class, fixture.user().username()));
    }

    @Test
    void userIsolationAndAdminOwnershipManagement() throws Exception {
        Fixture a = fixture(true);
        Fixture b = fixture(true);
        long tokenA = createToken(a, "token-a", List.of("INSERT"), false)
            .getResponse().getContentAsString().transform(this::id);
        long tokenB = createToken(b, "token-b", List.of("INSERT"), false)
            .getResponse().getContentAsString().transform(this::id);

        mockMvc.perform(get("/api/me/tokens/page")
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(Long.toString(tokenA)));
        mockMvc.perform(get("/api/me/tokens/" + tokenB)
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/me/tokens/" + tokenB)
                .header("Authorization", a.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"stolen\"}"))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/me/tokens/" + tokenB + "/rotate")
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/me/tokens/" + tokenB + "/revoke")
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/me/tokens/" + tokenB + "/delete")
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/me/tokens/" + tokenA + "/revoke")
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/me/tokens/delete")
                .header("Authorization", a.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + tokenA + "," + tokenB + "]}"))
            .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/me/tokens/" + tokenA)
                .header("Authorization", a.userSession().bearer()))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/tokens/page")
                .param("ownerType", "USER")
                .param("ownerUserId", Long.toString(b.user().id()))
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value(Long.toString(tokenB)))
            .andExpect(jsonPath("$.items[0].ownerUserId").value(Long.toString(b.user().id())));

        mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "admin-only",
                    "dataSourceId", Long.parseLong(a.dataSourceId()),
                    "inputPluginCode", "json",
                    "allowedTables", List.of(table("GRANT_A", "ITEM")),
                    "allowedOperations", List.of("INSERT"),
                    "allowTableInfo", false,
                    "enabled", true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenInfo.ownerType").value("ADMIN"))
            .andExpect(jsonPath("$.tokenInfo.ownerUserId").doesNotExist());

        Map<String, Object> badOwner = tokenBody(
            Long.parseLong(b.dataSourceId()), List.of(table("GRANT_A", "ITEM")),
            List.of("INSERT"), false);
        badOwner.put("dataSourceId", Long.parseLong(a.dataSourceId()));
        mockMvc.perform(put("/api/admin/tokens/" + tokenB)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(badOwner)))
            .andExpect(status().isForbidden());

        Map<String, Object> badPlugin = tokenBody(
            Long.parseLong(b.dataSourceId()), List.of(table("GRANT_A", "ITEM")),
            List.of("INSERT"), false);
        badPlugin.put("inputPluginCode", "other");
        mockMvc.perform(put("/api/admin/tokens/" + tokenB)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(badPlugin)))
            .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/admin/tokens/" + tokenB)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"managed-by-admin\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("managed-by-admin"))
            .andExpect(jsonPath("$.ownerType").value("USER"))
            .andExpect(jsonPath("$.ownerUserId").value(Long.toString(b.user().id())));

        mockMvc.perform(post("/api/admin/tokens/" + tokenB + "/rotate")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenInfo.ownerType").value("USER"))
            .andExpect(jsonPath("$.tokenInfo.ownerUserId").value(Long.toString(b.user().id())));
    }

    @Test
    void meAuthBoundariesAndStrictRequestFields() throws Exception {
        Fixture fixture = fixture(true);
        mockMvc.perform(get("/api/me/tokens/page"))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/me/tokens/page")
                .header("Authorization", "Bearer " + adminToken))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/admin/tokens/page")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isForbidden());

        MvcResult token = createToken(fixture, "machine", List.of("INSERT"), false);
        String machineToken = objectMapper.readTree(token.getResponse().getContentAsString())
            .get("token").asText();
        mockMvc.perform(get("/api/me/tokens/page")
                .header("Authorization", "Bearer " + machineToken))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/me/tokens/999999/rotate")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isNotFound());
        assertEquals(1, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE result = 'FAILED' "
                + "AND object_type = 'api_token' AND object_id = '999999' AND actor_username = ?",
            fixture.user().username()));

        UserRecord firstLogin = userService.create(
            "first-login-" + suffix(), "Password123!", "USER", true);
        AuthTestSupport.Session firstSession = AuthTestSupport.login(
            mockMvc, objectMapper, firstLogin.username(), "Password123!");
        mockMvc.perform(get("/api/me/tokens/page")
                .header("Authorization", firstSession.bearer()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));

        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"bad\",\"dataSourceId\":" + fixture.dataSourceId()
                    + ",\"allowedTables\":[{\"schema\":\"GRANT_A\",\"table\":\"ITEM\"}],"
                    + "\"inputPluginCode\":\"json\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"bad\",\"dataSourceId\":" + fixture.dataSourceId()
                    + ",\"allowedTables\":[{\"schema\":\"GRANT_A\",\"table\":\"ITEM\"}],"
                    + "\"ownerType\":\"ADMIN\"}"))
            .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/me/tokens/1")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"dataSourceId\":" + fixture.dataSourceId() + "}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void userTokenCreationRejectsOutOfScopeAndAllowsTableInfoOnly() throws Exception {
        Fixture fixture = fixture(true);
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tokenBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "NO_SUCH")),
                    List.of("INSERT"), false))))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tokenBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("UPDATE"), false))))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tokenBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of(), false))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tokenBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of(), true))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tokenInfo.allowTableInfo").value(true))
            .andExpect(jsonPath("$.tokenInfo.allowedOperations.length()").value(0));

        UserRecord noGrant = createUser("no-grant-", true);
        AuthTestSupport.Session noGrantSession = AuthTestSupport.login(
            mockMvc, objectMapper, noGrant.username(), "Password123!");
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", noGrantSession.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tokenBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("INSERT"), false))))
            .andExpect(status().isForbidden());

        dataSourceService.update(Long.parseLong(fixture.dataSourceId()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null, null, false));
        mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", fixture.userSession().bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(tokenBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("INSERT"), false))))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("DATASOURCE_DISABLED"));
    }

    @Test
    void grantEditAndRevokeInvalidateUserTokensOnly() throws Exception {
        Fixture fixture = fixture(true);
        long userId = fixture.user().id();
        MvcResult userTokenResult = createToken(fixture, "grant-dependent", List.of("INSERT"), true);
        long userTokenId = objectMapper.readTree(userTokenResult.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        MvcResult adminTokenResult = mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "admin-token-" + suffix(),
                    "dataSourceId", Long.parseLong(fixture.dataSourceId()),
                    "inputPluginCode", "json",
                    "allowedTables", List.of(table("GRANT_A", "ITEM")),
                    "allowedOperations", List.of("INSERT"),
                    "allowTableInfo", false,
                    "enabled", true))))
            .andExpect(status().isOk())
            .andReturn();
        long adminTokenId = objectMapper.readTree(adminTokenResult.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();

        mockMvc.perform(put("/api/admin/data-source-grants/" + fixture.grantId())
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "allowedTables", List.of(table("GRANT_A", "ITEM")),
                    "allowedOperations", List.of("INSERT"),
                    "allowTableInfo", false,
                    "version", 0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userTokensRevoked").value(1));
        assertEquals(1, tokenRevoked(userId, fixture.dataSourceId(), userTokenId));
        assertEquals(0, tokenRevoked(null, fixture.dataSourceId(), adminTokenId));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND object_id = ? AND summary LIKE ?",
            "DATA_SOURCE_GRANT_UPDATE", Long.toString(fixture.grantId()), "%userTokensRevoked=1%"));
        mockMvc.perform(get("/api/me/tokens/" + userTokenId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));

        mockMvc.perform(post("/api/admin/data-source-grants/" + fixture.grantId() + "/revoke")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1}"))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/admin/users/" + userId + "/data-source-grants")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    Long.parseLong(fixture.dataSourceId()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("INSERT"),
                    true))))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/me/tokens/" + userTokenId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true));
    }

    @Test
    void userDisableRevokesUserTokensAndNotAdminTokensButDataSourcePauseDoesNot() throws Exception {
        Fixture fixture = fixture(true);
        long userId = fixture.user().id();
        MvcResult userToken = createToken(fixture, "disable-dependent", List.of("INSERT"), false);
        long userTokenId = objectMapper.readTree(userToken.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        MvcResult adminTokenResult = mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of(
                    "name", "admin-survives-" + suffix(),
                    "dataSourceId", Long.parseLong(fixture.dataSourceId()),
                    "inputPluginCode", "json",
                    "allowedTables", List.of(table("GRANT_A", "ITEM")),
                    "allowedOperations", List.of("INSERT"),
                    "allowTableInfo", false,
                    "enabled", true))))
            .andExpect(status().isOk())
            .andReturn();
        long adminTokenId = objectMapper.readTree(adminTokenResult.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();

        mockMvc.perform(put("/api/admin/users/" + userId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"USER\",\"enabled\":false}"))
            .andExpect(status().isOk());
        assertEquals(1, tokenRevoked(userId, fixture.dataSourceId(), userTokenId));
        assertEquals(0, tokenRevoked(null, fixture.dataSourceId(), adminTokenId));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'USER_UPDATE' AND object_id = ? AND summary LIKE ?",
            Long.toString(userId), "%userTokensRevoked=1%"));
        mockMvc.perform(get("/api/me/data-sources")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(put("/api/admin/users/" + userId)
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"USER\",\"enabled\":true}"))
            .andExpect(status().isOk());
        assertEquals(1, tokenRevoked(userId, fixture.dataSourceId(), userTokenId));

        AuthTestSupport.Session freshSession = AuthTestSupport.login(
            mockMvc, objectMapper, fixture.user().username(), "Password123!");
        MvcResult newToken = createToken(freshSession, fixture, "ds-pause", List.of("INSERT"), false);
        long newTokenId = objectMapper.readTree(newToken.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        mockMvc.perform(put("/api/admin/datasources/" + fixture.dataSourceId())
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0,\"enabled\":false}"))
            .andExpect(status().isOk());
        assertEquals(0, tokenRevoked(userId, fixture.dataSourceId(), newTokenId));
        mockMvc.perform(get("/api/me/data-sources")
                .header("Authorization", freshSession.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(put("/api/admin/datasources/" + fixture.dataSourceId())
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1,\"enabled\":true}"))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/me/tokens/" + newTokenId + "/rotate")
                .header("Authorization", freshSession.bearer()))
            .andExpect(status().isOk());
    }

    @Test
    void lostAuthorizationStillAllowsRevokeAndDelete() throws Exception {
        Fixture fixture = fixture(true);
        MvcResult created = createToken(fixture, "lost-auth", List.of("INSERT"), false);
        long tokenId = objectMapper.readTree(created.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        mockMvc.perform(post("/api/admin/data-source-grants/" + fixture.grantId() + "/revoke")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userTokensRevoked").value(1));
        mockMvc.perform(post("/api/me/tokens/" + tokenId + "/revoke")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/me/tokens/" + tokenId + "/delete")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk());
        mockMvc.perform(get("/api/me/tokens/" + tokenId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isNotFound());
    }

    private MvcResult createToken(
        Fixture fixture,
        String name,
        List<String> operations,
        boolean allowTableInfo
    ) throws Exception {
        return createToken(fixture.userSession(), fixture, name, operations, allowTableInfo);
    }

    private MvcResult createToken(
        AuthTestSupport.Session session,
        Fixture fixture,
        String name,
        List<String> operations,
        boolean allowTableInfo
    ) throws Exception {
        Map<String, Object> body = tokenBody(
            Long.parseLong(fixture.dataSourceId()),
            List.of(table("GRANT_A", "ITEM")),
            operations,
            allowTableInfo);
        body.put("name", name);
        return mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andReturn();
    }

    private Fixture fixture(boolean allowTableInfo) throws Exception {
        String suffix = suffix();
        String url = "jdbc:h2:mem:user_token_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS GRANT_A");
            statement.execute("CREATE TABLE GRANT_A.ITEM (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
        }
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "user-token-ds-" + suffix,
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
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            allowTableInfo));
        UserRecord user = createUser("user-token-", true);
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, user.username(), "Password123!");
        MvcResult grantResult = mockMvc.perform(post("/api/admin/users/" + user.id() + "/data-source-grants")
                .header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    Long.parseLong(dataSource.id()),
                    List.of(table("GRANT_A", "ITEM")),
                    List.of("INSERT", "SELECT"),
                    allowTableInfo))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(grantResult.getResponse().getContentAsString()).get("id").asLong();
        return new Fixture(user, dataSource, session, grantId);
    }

    private UserRecord createUser(String prefix, boolean enabled) {
        UserRecord user = userService.create(prefix + suffix(), "Password123!", "USER", enabled);
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE id = ?", user.id());
        return user;
    }

    private int tokenRevoked(Long ownerUserId, String dataSourceId, long tokenId) {
        Integer value = ownerUserId == null
            ? jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL",
                Integer.class, tokenId)
            : jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_token WHERE id = ? AND owner_user_id = ? AND revoked_at IS NOT NULL",
                Integer.class, tokenId, ownerUserId);
        return value == null ? 0 : value;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private long id(String json) {
        try {
            return objectMapper.readTree(json).get("tokenInfo").get("id").asLong();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static Map<String, Object> tokenBody(
        long dataSourceId,
        List<Map<String, Object>> tables,
        List<String> operations,
        boolean allowTableInfo
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "token-" + suffix());
        body.put("dataSourceId", dataSourceId);
        body.put("allowedTables", tables);
        body.put("allowedOperations", operations);
        body.put("allowTableInfo", allowTableInfo);
        body.put("enabled", true);
        return body;
    }

    private static Map<String, Object> grantBody(
        long dataSourceId,
        List<Map<String, Object>> tables,
        List<String> operations,
        boolean allowTableInfo
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dataSourceId", dataSourceId);
        body.put("allowedTables", tables);
        body.put("allowedOperations", operations);
        body.put("allowTableInfo", allowTableInfo);
        return body;
    }

    private static Map<String, Object> table(String schema, String table) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("catalog", null);
        value.put("schema", schema);
        value.put("table", table);
        return value;
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private record Fixture(
        UserRecord user,
        DataSourceResponse dataSource,
        AuthTestSupport.Session userSession,
        long grantId
    ) {
        String dataSourceId() {
            return dataSource.id();
        }

        String dataSourceName() {
            return dataSource.name();
        }
    }
}
