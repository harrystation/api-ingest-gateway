package com.harrystation.ingest.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "MYSQL_V12_STEP3_TEST", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
class MySqlUserTokenIT {

    private static String host;
    private static String port;
    private static String user;
    private static String password;
    private static String targetSchema;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private UserService userService;

    @Autowired
    private JdbcDriverRepository driverRepository;

    private String adminToken;

    @BeforeAll
    static void createTargetSchema() throws Exception {
        host = requireEnv("MYSQL_HOST");
        port = requireEnv("MYSQL_PORT");
        user = requireEnv("MYSQL_USER");
        password = requireEnv("MYSQL_PASSWORD");
        targetSchema = "gateway_v12_step3_target_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        try (Connection connection = DriverManager.getConnection(serverUrl(), user, password);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + targetSchema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            statement.execute("CREATE TABLE `" + targetSchema + "`.ITEM "
                + "(ID BIGINT PRIMARY KEY, NAME VARCHAR(100)) ENGINE=InnoDB");
        }
    }

    @AfterAll
    static void dropTargetSchema() throws Exception {
        if (host == null) {
            return;
        }
        try (Connection connection = DriverManager.getConnection(serverUrl(), user, password);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + targetSchema + "`");
        }
    }

    @BeforeEach
    void prepareAdmin() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
    }

    @Test
    void grantEditRevokesUserTokensButNotAdminTokensOnMySql() throws Exception {
        Fixture fixture = fixture();
        MvcResult userToken = createUserToken(fixture, "mysql-grant-user-token");
        long userTokenId = objectMapper.readTree(userToken.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        MvcResult adminTokenResult = createAdminToken(fixture);
        long adminTokenId = objectMapper.readTree(adminTokenResult.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();

        mockMvc.perform(put("/api/admin/data-source-grants/" + fixture.grantId())
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantUpdateBody(
                    List.of(table()), List.of("INSERT"), false, 0))))
            .andExpect(status().isOk());
        assertEquals(1, tokenRevoked(userTokenId));
        assertEquals(0, tokenRevoked(adminTokenId));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'DATA_SOURCE_GRANT_UPDATE' "
                + "AND object_id = ? AND summary LIKE ?",
            Long.toString(fixture.grantId()), "%userTokensRevoked=1%"));
        mockMvc.perform(get("/api/me/tokens/" + userTokenId)
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0));
    }

    @Test
    void userDisableRevokesTokensAndDataSourcePauseDoesNotOnMySql() throws Exception {
        Fixture fixture = fixture();
        MvcResult userToken = createUserToken(fixture, "mysql-disable-token");
        long userTokenId = objectMapper.readTree(userToken.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        MvcResult adminTokenResult = createAdminToken(fixture);
        long adminTokenId = objectMapper.readTree(adminTokenResult.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();

        mockMvc.perform(put("/api/admin/users/" + fixture.user().id())
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"USER\",\"enabled\":false}"))
            .andExpect(status().isOk());
        assertEquals(1, tokenRevoked(userTokenId));
        assertEquals(0, tokenRevoked(adminTokenId));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE action = 'USER_UPDATE' AND object_id = ? "
                + "AND summary LIKE ?",
            Long.toString(fixture.user().id()), "%userTokensRevoked=1%"));
        mockMvc.perform(get("/api/me/data-sources")
                .header("Authorization", fixture.userSession().bearer()))
            .andExpect(status().isUnauthorized());

        mockMvc.perform(put("/api/admin/users/" + fixture.user().id())
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"USER\",\"enabled\":true}"))
            .andExpect(status().isOk());
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, fixture.user().username(), "Password123!");
        MvcResult pauseToken = createUserToken(fixture, session, "mysql-pause-token");
        long pauseTokenId = objectMapper.readTree(pauseToken.getResponse().getContentAsString())
            .get("tokenInfo").get("id").asLong();
        mockMvc.perform(put("/api/admin/datasources/" + fixture.dataSource().id())
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0,\"enabled\":false}"))
            .andExpect(status().isOk());
        assertEquals(0, tokenRevoked(pauseTokenId));
        mockMvc.perform(get("/api/me/data-sources")
                .header("Authorization", session.bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(0));
        mockMvc.perform(put("/api/admin/datasources/" + fixture.dataSource().id())
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1,\"enabled\":true}"))
            .andExpect(status().isOk());
    }

    @Test
    void ownershipShapeAndGrantIdentityConstraintsOnMySql() throws Exception {
        Fixture fixture = fixture();
        UserRecord other = userService.create("mysql-other-" + suffix(), "Password123!", "USER", true);
        long dataSourceId = Long.parseLong(fixture.dataSource().id());

        assertThrowsDataIntegrity(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('mysql-bad-admin', ?, 'json', ?, 'igt_bad_admin', '[\"ITEM\"]', '[\"INSERT\"]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'ADMIN', ?, NULL, NULL, FALSE)",
            dataSourceId, "1".repeat(64), fixture.user().id());
        assertThrowsDataIntegrity(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('mysql-bad-grant-owner', ?, 'json', ?, 'igt_bad_grant', '[\"ITEM\"]', '[\"INSERT\"]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'USER', ?, ?, 0, FALSE)",
            dataSourceId, "2".repeat(64), other.id(), fixture.grantId());
        assertThrowsDataIntegrity(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('mysql-bad-capability', ?, 'json', ?, 'igt_bad_cap', '[\"ITEM\"]', '[]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'ADMIN', NULL, NULL, NULL, FALSE)",
            dataSourceId, "3".repeat(64));
        assertTrue(tokenRevoked(createUserToken(fixture, "mysql-constraint-valid")
            .getResponse().getContentAsString().transform(this::id)) == 0);
    }

    private MvcResult createUserToken(Fixture fixture, String name) throws Exception {
        return createUserToken(fixture, fixture.userSession(), name);
    }

    private MvcResult createUserToken(
        Fixture fixture,
        AuthTestSupport.Session session,
        String name
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("dataSourceId", Long.parseLong(fixture.dataSource().id()));
        body.put("allowedTables", List.of(table()));
        body.put("allowedOperations", List.of("INSERT"));
        body.put("allowTableInfo", true);
        body.put("enabled", true);
        return mockMvc.perform(post("/api/me/tokens")
                .header("Authorization", session.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andReturn();
    }

    private MvcResult createAdminToken(Fixture fixture) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "mysql-admin-token-" + suffix());
        body.put("dataSourceId", Long.parseLong(fixture.dataSource().id()));
        body.put("inputPluginCode", "json");
        body.put("allowedTables", List.of(table()));
        body.put("allowedOperations", List.of("INSERT"));
        body.put("allowTableInfo", false);
        body.put("enabled", true);
        return mockMvc.perform(post("/api/admin/tokens")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)))
            .andExpect(status().isOk())
            .andReturn();
    }

    private Fixture fixture() throws Exception {
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "mysql-step3-ds-" + suffix(),
            driverRepository.findByCode("mysql").orElseThrow().id(),
            targetUrl(),
            user,
            password,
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
            true));
        UserRecord userRecord = userService.create("mysql-step3-" + suffix(), "Password123!", "USER", true);
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE id = ?", userRecord.id());
        AuthTestSupport.Session session = AuthTestSupport.login(
            mockMvc, objectMapper, userRecord.username(), "Password123!");
        Map<String, Object> grantBody = new LinkedHashMap<>();
        grantBody.put("dataSourceId", Long.parseLong(dataSource.id()));
        grantBody.put("allowedTables", List.of(table()));
        grantBody.put("allowedOperations", List.of("INSERT", "SELECT"));
        grantBody.put("allowTableInfo", true);
        MvcResult grant = mockMvc.perform(post("/api/admin/users/" + userRecord.id() + "/data-source-grants")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody)))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(grant.getResponse().getContentAsString()).get("id").asLong();
        return new Fixture(userRecord, dataSource, session, grantId);
    }

    private long id(String json) {
        try {
            return objectMapper.readTree(json).get("tokenInfo").get("id").asLong();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private int tokenRevoked(long tokenId) {
        return count("SELECT COUNT(*) FROM api_token WHERE id = ? AND revoked_at IS NOT NULL", tokenId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private void assertThrowsDataIntegrity(String sql, Object... args) {
        boolean rejected = false;
        try {
            jdbcTemplate.update(sql, args);
        } catch (DataAccessException ex) {
            rejected = true;
        }
        assertTrue(rejected);
    }

    private static Map<String, Object> table() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("catalog", targetSchema);
        value.put("schema", null);
        value.put("table", "ITEM");
        return value;
    }

    private static Map<String, Object> grantUpdateBody(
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

    private String bearer() {
        return "Bearer " + adminToken;
    }

    private static String targetUrl() {
        return "jdbc:mysql://" + host + ":" + port + "/" + targetSchema
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }

    private static String serverUrl() {
        return "jdbc:mysql://" + host + ":" + port
            + "/?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("missing env " + name);
        }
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
    }
}
