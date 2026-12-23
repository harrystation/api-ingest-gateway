package com.harrystation.ingest;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.grant.DataSourceGrantCreateRequest;
import com.harrystation.ingest.grant.DataSourceGrantResponse;
import com.harrystation.ingest.grant.DataSourceGrantService;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import com.harrystation.ingest.token.UserTokenCreateRequest;
import com.harrystation.ingest.token.UserTokenService;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
public abstract class Step4TestSupport {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected JdbcDriverRepository driverRepository;

    @Autowired
    protected DataSourceService dataSourceService;

    @Autowired
    protected UserService userService;

    @Autowired
    protected DataSourceGrantService grantService;

    @Autowired
    protected ApiTokenService tokenService;

    @Autowired
    protected UserTokenService userTokenService;

    protected Target newTarget(boolean otherSchema) throws Exception {
        String name = "step4_target_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:" + name + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String catalog;
        String schema;
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            catalog = connection.getCatalog();
            schema = connection.getSchema();
            statement.execute("""
                CREATE TABLE AI_SCORE (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(32) NOT NULL UNIQUE,
                    USER_ID BIGINT NOT NULL,
                    SCORE DECIMAL(10, 2),
                    SUMMARY VARCHAR(200),
                    ACTIVE BOOLEAN,
                    CREATED_AT TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
            if (otherSchema) {
                statement.execute("CREATE SCHEMA OTHER");
                statement.execute("""
                    CREATE TABLE OTHER.AI_SCORE (
                        ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                        CODE VARCHAR(32) NOT NULL UNIQUE,
                        USER_ID BIGINT NOT NULL,
                        SCORE DECIMAL(10, 2),
                        SUMMARY VARCHAR(200),
                        ACTIVE BOOLEAN,
                        CREATED_AT TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            }
        }
        return new Target(url, catalog, schema);
    }

    protected DataSourceResponse createDataSource(
        Target target,
        List<DataOperation> operations,
        boolean allowTableInfo
    ) {
        return dataSourceService.create(new DataSourceRequest(
            "step4-ds-" + suffix(),
            driverRepository.findByCode("h2").orElseThrow().id(),
            target.url(),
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
            allowTableInfo));
    }

    protected UserRecord createUser(String prefix) {
        return userService.create(prefix + suffix(), "Password123!", "USER", true);
    }

    protected DataSourceGrantResponse createGrant(
        long userId,
        long dataSourceId,
        List<TableIdentity> tables,
        List<DataOperation> operations,
        boolean allowTableInfo
    ) {
        return grantService.create(userId, new DataSourceGrantCreateRequest(
            dataSourceId, tables, operations, allowTableInfo));
    }

    protected CreatedToken createAdminToken(
        long dataSourceId,
        List<TableIdentity> tables,
        List<DataOperation> operations,
        boolean allowTableInfo
    ) {
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            "step4-admin-token-" + suffix(),
            dataSourceId,
            "json",
            tables,
            operations,
            true,
            null,
            allowTableInfo));
        return new CreatedToken(created.token(), Long.parseLong(created.tokenInfo().id()));
    }

    protected UserTokenFixture createUserTokenFixture(
        Target target,
        List<DataOperation> dataSourceOperations,
        boolean dataSourceTableInfo,
        List<DataOperation> grantOperations,
        boolean grantTableInfo,
        List<DataOperation> tokenOperations,
        boolean tokenTableInfo
    ) {
        DataSourceResponse dataSource = createDataSource(target, dataSourceOperations, dataSourceTableInfo);
        UserRecord user = createUser("step4-user-");
        List<TableIdentity> tables = List.of(table());
        DataSourceGrantResponse grant = createGrant(
            user.id(), Long.parseLong(dataSource.id()), tables, grantOperations, grantTableInfo);
        ApiTokenSecretResponse created = userTokenService.createForUser(user.id(), new UserTokenCreateRequest(
            "step4-user-token-" + suffix(),
            Long.parseLong(dataSource.id()),
            tables,
            tokenOperations,
            tokenTableInfo,
            true,
            null));
        return new UserTokenFixture(
            user,
            dataSource,
            Long.parseLong(grant.id()),
            new CreatedToken(created.token(), Long.parseLong(created.tokenInfo().id())));
    }

    protected long adminActorId() {
        Long id = jdbcTemplate.queryForObject(
            "SELECT id FROM sys_user WHERE username = 'admin'", Long.class);
        if (id == null) {
            throw new IllegalStateException("admin user missing");
        }
        return id;
    }

    protected String adminAccessToken() throws Exception {
        jdbcTemplate.update("UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        return AuthTestSupport.login(mockMvc, objectMapper, "admin", "admin").accessToken();
    }

    protected MvcResult startData(String rawToken, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    protected MvcResult startTableInfo(String rawToken, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + rawToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    protected ResultActions finish(MvcResult initial) throws Exception {
        return mockMvc.perform(asyncDispatch(initial));
    }

    protected static TableIdentity table() {
        return new TableIdentity(null, null, "AI_SCORE");
    }

    protected static String selectBody() {
        return """
            {"operation":"SELECT","table":"AI_SCORE","columns":["ID","CODE"],"limit":10}
            """;
    }

    protected static String insertBody(String code) {
        return """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"%s","USER_ID":1}]}
            """.formatted(code);
    }

    protected static String tableInfoBody(boolean includeSample) {
        return """
            {"requestId":"step4-table-info","table":"AI_SCORE","includeSample":%s}
            """.formatted(includeSample);
    }

    protected int rowCount(Target target, String table) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    protected void targetExecute(Target target, String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    protected int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    protected record Target(String url, String catalog, String schema) {
    }

    protected record CreatedToken(String raw, long id) {
    }

    protected record UserTokenFixture(
        UserRecord user,
        DataSourceResponse dataSource,
        long grantId,
        CreatedToken token
    ) {
    }
}
