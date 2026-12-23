package com.harrystation.ingest.grant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "MYSQL_V12_STEP2_TEST", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
class MySqlGrantIT {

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

    @Autowired
    private DataSourceGrantService grantService;

    @MockitoSpyBean
    private GrantTableValidator tableValidator;

    private String adminToken;

    @BeforeAll
    static void createTargetSchema() throws Exception {
        host = requireEnv("MYSQL_HOST");
        port = requireEnv("MYSQL_PORT");
        user = requireEnv("MYSQL_USER");
        password = requireEnv("MYSQL_PASSWORD");
        targetSchema = "gateway_v12_target_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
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
    void prepare() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        adminToken = AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
        reset(tableValidator);
    }

    @Test
    void grantLifecycleCompositeConstraintAndAuditOnMySql() throws Exception {
        DataSourceResponse dataSource = createDataSource(
            "mysql-grant-ds-", List.of(DataOperation.SELECT, DataOperation.INSERT), true);
        UserRecord user = createUser("mysql-grant-user-", "USER", true);
        UserRecord otherUser = createUser("mysql-grant-other-", "USER", true);
        DataSourceResponse otherDataSource = createDataSource(
            "mysql-grant-other-ds-", List.of(DataOperation.SELECT), false);

        Map<String, Object> createBody = grantBody(
            Long.parseLong(dataSource.id()),
            List.of(table(Long.parseLong(dataSource.id()))),
            List.of("SELECT"),
            true);
        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createBody)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedTables[0].catalog").value(targetSchema))
            .andExpect(jsonPath("$.allowedOperations[0]").value("SELECT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            user.id(), Long.parseLong(dataSource.id())));
        assertEquals(1, count("SELECT COUNT(*) FROM admin_audit_log WHERE action = ? AND object_id = ? AND result = ?",
            "DATA_SOURCE_GRANT_CREATE", Long.toString(grantId), "SUCCESS"));

        mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createBody)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("ALREADY_EXISTS"));

        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateBody(
                    List.of(table(Long.parseLong(dataSource.id()))), List.of("INSERT"), false, 0))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(1));
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(updateBody(
                    List.of(table(Long.parseLong(dataSource.id()))), List.of("INSERT"), false, 0))))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true));
        assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant_current WHERE grant_id = ?", grantId));

        jdbcTemplate.update("DELETE FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
            user.id(), Long.parseLong(dataSource.id()));
        assertThrowsDataIntegrity("INSERT INTO data_source_grant_current (user_id, data_source_id, grant_id) "
            + "VALUES (?, ?, ?)", otherUser.id(), Long.parseLong(dataSource.id()), grantId);
        assertThrowsDataIntegrity("INSERT INTO data_source_grant_current (user_id, data_source_id, grant_id) "
            + "VALUES (?, ?, ?)", user.id(), Long.parseLong(otherDataSource.id()), grantId);

        ApiException delete = assertThrowsApi(() -> dataSourceService.delete(Long.parseLong(dataSource.id())));
        assertEquals("DATASOURCE_IN_USE", delete.getCode());
        assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant WHERE user_id = ? AND data_source_id = ?",
            user.id(), Long.parseLong(dataSource.id())));
    }

    @Test
    void grantUpdateOmissionAndEffectiveInvalidationOnMySql() throws Exception {
        DataSourceResponse dataSource = createDataSource(
            "mysql-omit-ds-", List.of(DataOperation.SELECT, DataOperation.INSERT), true);
        UserRecord user = createUser("mysql-omit-user-", "USER", true);
        long dataSourceId = Long.parseLong(dataSource.id());
        MvcResult created = mockMvc.perform(post(grantPath(user.id()))
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(grantBody(
                    dataSourceId, List.of(table(dataSourceId)), List.of("INSERT"), true))))
            .andExpect(status().isOk())
            .andReturn();
        long grantId = objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        Map<String, Object> omitCapabilities = new LinkedHashMap<>();
        omitCapabilities.put("allowedTables", List.of(table(dataSourceId)));
        omitCapabilities.put("version", 0);
        mockMvc.perform(put("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(omitCapabilities)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.version").value(1));

        long adminId = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_user WHERE username = 'admin'", Long.class);
        userService.update(user.id(), "USER", false, adminId);
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.allowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.allowTableInfo").value(true))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));
        userService.update(user.id(), "USER", true, adminId);
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(true));

        dataSourceService.update(dataSourceId, new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null, null, false));
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.dataSourceEnabled").value(false))
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));
        dataSourceService.update(dataSourceId, new DataSourceRequest(
            null, null, null, null, null, null, 1L, null, null, null, null, null, null, true));
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(jsonPath("$.effectiveAllowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(true));

        mockMvc.perform(post("/api/admin/data-source-grants/" + grantId + "/revoke")
                .header("Authorization", bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":1}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revoked").value(true));
        mockMvc.perform(get("/api/admin/data-source-grants/" + grantId)
                .header("Authorization", bearer()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.effectiveAllowedOperations.length()").value(0))
            .andExpect(jsonPath("$.effectiveAllowTableInfo").value(false));
    }

    @Test
    void controlledConcurrentCreateLeavesOneCurrentGrantOnMySql() throws Exception {
        DataSourceResponse dataSource = createDataSource("mysql-conc-ds-", List.of(DataOperation.SELECT), false);
        UserRecord user = createUser("mysql-conc-user-", "USER", true);
        CountDownLatch bothAtMetadata = new CountDownLatch(2);
        doAnswer(invocation -> {
            bothAtMetadata.countDown();
            assertTrue(bothAtMetadata.await(5, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(tableValidator).resolveAndNormalize(any(), anyList());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DataSourceGrantResponse> first = executor.submit(() -> createGrant(user, dataSource));
            Future<DataSourceGrantResponse> second = executor.submit(() -> createGrant(user, dataSource));
            int successes = 0;
            int conflicts = 0;
            for (Future<DataSourceGrantResponse> future : List.of(first, second)) {
                try {
                    future.get(15, TimeUnit.SECONDS);
                    successes++;
                } catch (java.util.concurrent.ExecutionException ex) {
                    if (ex.getCause() instanceof ApiException api && api.getStatus().value() == 409) {
                        conflicts++;
                    } else {
                        throw ex;
                    }
                }
            }
            assertEquals(1, successes);
            assertEquals(1, conflicts);
            assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant WHERE user_id = ? AND data_source_id = ?",
                user.id(), Long.parseLong(dataSource.id())));
            assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
                user.id(), Long.parseLong(dataSource.id())));
        } finally {
            executor.shutdownNow();
        }
    }

    private DataSourceGrantResponse createGrant(UserRecord user, DataSourceResponse dataSource) {
        return grantService.create(
            user.id(),
            new DataSourceGrantCreateRequest(
                Long.parseLong(dataSource.id()),
                List.of(new TableIdentity(targetSchema, null, "ITEM")),
                List.of(DataOperation.SELECT),
                false));
    }

    private DataSourceResponse createDataSource(
        String namePrefix,
        List<DataOperation> operations,
        boolean allowTableInfo
    ) {
        return dataSourceService.create(new DataSourceRequest(
            namePrefix + suffix(),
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
            operations,
            allowTableInfo));
    }

    private UserRecord createUser(String prefix, String role, boolean enabled) {
        return userService.create(prefix + suffix(), "Password123!", role, enabled);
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

    private static Map<String, Object> table(long dataSourceId) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("catalog", targetSchema);
        value.put("schema", null);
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

    private void assertThrowsDataIntegrity(String sql, Object... args) {
        boolean rejected = false;
        try {
            jdbcTemplate.update(sql, args);
        } catch (DataIntegrityViolationException ex) {
            rejected = true;
        }
        assertTrue(rejected);
    }

    private static ApiException assertThrowsApi(Runnable action) {
        try {
            action.run();
        } catch (ApiException ex) {
            return ex;
        }
        throw new AssertionError("expected ApiException");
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
}
