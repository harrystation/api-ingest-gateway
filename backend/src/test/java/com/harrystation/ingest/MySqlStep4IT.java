package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.apikey.ApiKeyCreateRequest;
import com.harrystation.ingest.apikey.ApiKeyResponse;
import com.harrystation.ingest.apikey.ApiKeyService;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.grant.DataSourceGrantRevokeRequest;
import com.harrystation.ingest.grant.DataSourceGrantService;
import com.harrystation.ingest.token.UserTokenCreateRequest;
import com.harrystation.ingest.token.UserTokenService;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "MYSQL_V12_STEP4_TEST", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
class MySqlStep4IT {

    private static String host;
    private static String port;
    private static String mysqlUser;
    private static String mysqlPassword;
    private static String targetSchema;
    private static String otherSchema;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private DataSourceGrantService grantService;

    @Autowired
    private UserService userService;

    @Autowired
    private UserTokenService userTokenService;

    @Autowired
    private ApiKeyService apiKeyService;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @MockitoSpyBean
    private DataExecutionPool executionPool;

    private final AtomicReference<Runnable> queued = new AtomicReference<>();

    @BeforeAll
    static void createSchemas() throws Exception {
        host = requireEnv("MYSQL_HOST");
        port = requireEnv("MYSQL_PORT");
        mysqlUser = requireEnv("MYSQL_USER");
        mysqlPassword = requireEnv("MYSQL_PASSWORD");
        targetSchema = "gateway_v12_step4_target_" + suffix();
        otherSchema = "gateway_v12_step4_other_" + suffix();
        try (Connection connection = DriverManager.getConnection(serverUrl(), mysqlUser, mysqlPassword);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + targetSchema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            statement.execute("CREATE DATABASE `" + otherSchema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
            statement.execute("CREATE TABLE `" + targetSchema + "`.AI_SCORE ("
                + "ID BIGINT AUTO_INCREMENT PRIMARY KEY, CODE VARCHAR(32) NOT NULL UNIQUE, "
                + "USER_ID BIGINT NOT NULL, SCORE DECIMAL(10,2), SUMMARY VARCHAR(200)) ENGINE=InnoDB");
            statement.execute("CREATE TABLE `" + otherSchema + "`.AI_SCORE LIKE `" + targetSchema + "`.AI_SCORE");
            for (int i = 0; i < 11; i++) {
                statement.execute("INSERT INTO `" + targetSchema + "`.AI_SCORE (CODE, USER_ID) VALUES ('mysql-"
                    + i + "', " + (i + 1) + ")");
            }
        }
    }

    @AfterAll
    static void dropSchemas() throws Exception {
        if (host == null) {
            return;
        }
        try (Connection connection = DriverManager.getConnection(serverUrl(), mysqlUser, mysqlPassword);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + targetSchema + "`");
            statement.execute("DROP DATABASE IF EXISTS `" + otherSchema + "`");
        }
    }

    @BeforeEach
    void resetPool() {
        reset(executionPool);
        queued.set(null);
    }

    @Test
    void tableInfoUsesNativeDdlAndRuntimeIntersectionOnMySql() throws Exception {
        Fixture fixture = fixture(true);
        finish(startTableInfo(fixture, """
            {"requestId":"mysql-ti","table":"AI_SCORE","includeSample":true}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.ddlSource").value("DATABASE"))
            .andExpect(jsonPath("$.data.ddlExact").value(true))
            .andExpect(jsonPath("$.data.ddl").value(org.hamcrest.Matchers.containsString("CREATE TABLE")))
            .andExpect(jsonPath("$.data.sample.returnedRows").value(10))
            .andExpect(jsonPath("$.data.sample.truncated").value(true))
            .andExpect(jsonPath("$.data.effectivePermissions.allowTableInfo").value(true));

        finish(startData(fixture, """
            {"operation":"SELECT","table":"AI_SCORE","columns":["ID"],"limit":10}
            """))
            .andExpect(status().isOk());

        dataSourceService.update(Long.parseLong(fixture.dataSource().id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.INSERT), true));
        finish(startData(fixture, """
            {"operation":"SELECT","table":"AI_SCORE","columns":["ID"],"limit":10}
            """))
            .andExpect(status().isForbidden());
        finish(startTableInfo(fixture, """
            {"requestId":"mysql-ti-no-sample","table":"AI_SCORE","includeSample":true}
            """))
            .andExpect(status().isForbidden());
        finish(startTableInfo(fixture, """
            {"requestId":"mysql-ti-describe","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isOk());

        grantService.revoke(fixture.grantId(), new DataSourceGrantRevokeRequest(0L));
        mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + fixture.token().raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"requestId":"mysql-ti-revoked","table":"AI_SCORE","includeSample":false}
                    """))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void queuedInsertRejectsGrantRevokeOnMySql() throws Exception {
        Fixture fixture = fixture(false);
        int before = targetRowCount();
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        MvcResult initial = startData(fixture, """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"queued-mysql","USER_ID":1}]}
            """);
        grantService.revoke(fixture.grantId(), new DataSourceGrantRevokeRequest(0L));
        queued.get().run();
        finish(initial)
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertEquals(before, targetRowCount());
    }

    @Test
    void legacyInsertStillObeysInsertCapabilityOnMySql() throws Exception {
        Fixture fixture = fixture(false);
        int before = targetRowCount();
        DataSourceResponse dataSource = fixture.dataSource();
        ApiKeyResponse key = apiKeyService.create(new ApiKeyCreateRequest(
            "mysql-step4-legacy-" + suffix(),
            Long.parseLong(dataSource.id()),
            List.of("AI_SCORE")));
        finishLegacy(key.key(), """
            {"table":"AI_SCORE","insert_data":[{"CODE":"legacy-mysql-ok","USER_ID":1}]}
            """)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(0));
        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.SELECT), true));
        finishLegacy(key.key(), """
            {"table":"AI_SCORE","insert_data":[{"CODE":"legacy-mysql-denied","USER_ID":2}]}
            """)
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value(403));
        ApiException create = assertThrows(ApiException.class, () -> apiKeyService.create(
            new ApiKeyCreateRequest(
                "mysql-step4-legacy-denied-" + suffix(),
                Long.parseLong(dataSource.id()),
                List.of("AI_SCORE"))));
        assertEquals(400, create.getStatus().value());
        assertEquals(before + 1, targetRowCount());
    }

    @Test
    void tableInfoRejectsCrossSchemaAndDisabledOwnerOnMySql() throws Exception {
        Fixture fixture = fixture(true);
        finish(startTableInfo(fixture, """
            {"requestId":"mysql-other","catalog":"%s","table":"AI_SCORE","includeSample":false}
            """.formatted(otherSchema)))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.message").value("表不存在或无权访问"));
        jdbcTemplate.update("UPDATE sys_user SET enabled = FALSE WHERE id = ?", fixture.user().id());
        finish(startTableInfo(fixture, """
            {"requestId":"mysql-disabled-owner","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void compositePrimaryKeyOrderMatchesNativeDdl() throws Exception {
        try (Connection connection = DriverManager.getConnection(targetUrl(), mysqlUser, mysqlPassword);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE COMPOSITE_ORDER (A INT NOT NULL, B INT, C INT NOT NULL, PRIMARY KEY (C, A))");
        }
        Fixture fixture = fixture(true, "COMPOSITE_ORDER");
        finish(startTableInfo(fixture, "{\"table\":\"COMPOSITE_ORDER\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.primaryKeys").value(org.hamcrest.Matchers.contains("C", "A")))
            .andExpect(jsonPath("$.data.ddlSource").value("DATABASE"))
            .andExpect(jsonPath("$.data.ddl").value(org.hamcrest.Matchers.containsString("PRIMARY KEY (" + (char)96 + "C" + (char)96 + "," + (char)96 + "A" + (char)96 + ")")));
    }
    private Fixture fixture(boolean tableInfo) { return fixture(tableInfo, "AI_SCORE"); }
    private Fixture fixture(boolean tableInfo, String tableName) {
        List<DataOperation> operations = tableInfo
            ? List.of(DataOperation.INSERT, DataOperation.SELECT)
            : List.of(DataOperation.INSERT, DataOperation.SELECT);
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "mysql-step4-ds-" + suffix(),
            driverRepository.findByCode("mysql").orElseThrow().id(),
            targetUrl(),
            mysqlUser,
            mysqlPassword,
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
        UserRecord user = userService.create("mysql-step4-user-" + suffix(), "Password123!", "USER", true);
        var grant = grantService.create(user.id(), new com.harrystation.ingest.grant.DataSourceGrantCreateRequest(
            Long.parseLong(dataSource.id()),
            List.of(new com.harrystation.ingest.token.TableIdentity(targetSchema, null, tableName)),
            operations,
            tableInfo));
        var token = userTokenService.createForUser(user.id(), new UserTokenCreateRequest(
            "mysql-step4-token-" + suffix(),
            Long.parseLong(dataSource.id()),
            List.of(new com.harrystation.ingest.token.TableIdentity(targetSchema, null, tableName)),
            operations,
            tableInfo,
            true,
            null));
        return new Fixture(user, dataSource, Long.parseLong(grant.id()), new CreatedToken(
            token.token(), Long.parseLong(token.tokenInfo().id())));
    }

    private MvcResult startData(Fixture fixture, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + fixture.token().raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private MvcResult startTableInfo(Fixture fixture, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + fixture.token().raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private org.springframework.test.web.servlet.ResultActions finish(MvcResult initial) throws Exception {
        return mockMvc.perform(asyncDispatch(initial));
    }

    private org.springframework.test.web.servlet.ResultActions finishLegacy(
        String rawKey,
        String body
    ) throws Exception {
        MvcResult initial = mockMvc.perform(post("/api/insert")
                .header("X-API-Key", rawKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        return mockMvc.perform(asyncDispatch(initial));
    }

    private int targetRowCount() throws Exception {
        try (Connection connection = DriverManager.getConnection(targetUrl(), mysqlUser, mysqlPassword);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM AI_SCORE")) {
            result.next();
            return result.getInt(1);
        }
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
        long grantId,
        CreatedToken token
    ) {
    }

    private record CreatedToken(String raw, long id) {
    }
}
