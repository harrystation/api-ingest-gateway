package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest
@AutoConfigureMockMvc
class DataApiTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private JdbcTemplate metaJdbcTemplate;

    @Test
    void machineTokenInsertSucceedsAndLogsCall() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(target.catalog(), target.schema(), "AI_SCORE")),
            List.of(DataOperation.INSERT));
        String body = """
            {
              "requestId": "req-insert-1",
              "operation": "INSERT",
              "table": "ai_score",
              "rows": [
                {"CODE": "c1", "USER_ID": 1001, "SCORE": "92.5", "SUMMARY": "hello"},
                {"code": "c2", "user_id": 1002, "score": "88.25", "summary": "world"}
              ]
            }
            """;

        dispatch(startAsync(token.raw(), body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.message").value("ok"))
            .andExpect(jsonPath("$.requestId").value("req-insert-1"))
            .andExpect(jsonPath("$.data.operation").value("INSERT"))
            .andExpect(jsonPath("$.data.table").value("AI_SCORE"))
            .andExpect(jsonPath("$.data.inputRows").value(2))
            .andExpect(jsonPath("$.data.affectedRows").value(2))
            .andExpect(jsonPath("$.data.affectedRowsReliable").value(true))
            .andExpect(jsonPath("$.data.transactional").value(true));

        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                 "SELECT COUNT(*), SUM(USER_ID), SUM(SCORE) FROM AI_SCORE")) {
            assertTrue(rs.next());
            assertEquals(2, rs.getInt(1));
            assertEquals(2003L, rs.getLong(2));
            assertEquals(0, new BigDecimal("180.75").compareTo(rs.getBigDecimal(3)));
        }
        Integer logs = metaJdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_call_log WHERE request_id = ? AND status = 'SUCCESS'",
            Integer.class,
            "req-insert-1");
        assertEquals(1, logs);
        Boolean transactional = metaJdbcTemplate.queryForObject(
            "SELECT transactional FROM data_call_log WHERE request_id = ?",
            Boolean.class,
            "req-insert-1");
        assertEquals(Boolean.TRUE, transactional);
    }

    @Test
    void transactionRollsBackAllRowsOnConstraintViolation() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));
        String body = """
            {
              "requestId": "req-rollback",
              "operation": "INSERT",
              "table": "AI_SCORE",
              "rows": [
                {"CODE": "same", "USER_ID": 1},
                {"CODE": "same", "USER_ID": 2}
              ]
            }
            """;

        dispatch(startAsync(token.raw(), body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TARGET_CONSTRAINT_VIOLATION"))
            .andExpect(jsonPath("$.requestId").value("req-rollback"));

        assertEquals(0, rowCount(target, "AI_SCORE"));
        Integer failedLogs = metaJdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_call_log WHERE request_id = ? AND status = 'FAILED'",
            Integer.class,
            "req-rollback");
        assertEquals(1, failedLogs);
    }

    @Test
    void nonTransactionalPolicyAllowsOnlySingleRowInsert() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.ALLOW_NON_TRANSACTIONAL);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));

        String multiRow = """
            {
              "operation": "INSERT",
              "table": "AI_SCORE",
              "rows": [
                {"CODE": "nt1", "USER_ID": 1},
                {"CODE": "nt2", "USER_ID": 2}
              ]
            }
            """;
        dispatch(startAsync(token.raw(), multiRow))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("ATOMIC_BATCH_UNSUPPORTED"));
        assertEquals(0, rowCount(target, "AI_SCORE"));

        String singleRow = """
            {
              "requestId": "req-nontx",
              "operation": "INSERT",
              "table": "AI_SCORE",
              "rows": [{"CODE": "nt1", "USER_ID": 1}]
            }
            """;
        dispatch(startAsync(token.raw(), singleRow))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.transactional").value(false))
            .andExpect(jsonPath("$.data.affectedRowsReliable").value(true));
        assertEquals(1, rowCount(target, "AI_SCORE"));
    }

    @Test
    void tokenAllowedDefaultSchemaCannotWriteSameNameInOtherSchema() throws Exception {
        Target target = newTarget(true);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));
        String body = """
            {
              "operation": "INSERT",
              "catalog": "%s",
              "schema": "OTHER",
              "table": "AI_SCORE",
              "rows": [{"CODE": "other1", "USER_ID": 7}]
            }
            """.formatted(target.catalog());

        dispatch(startAsync(token.raw(), body))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertEquals(0, rowCount(target, "AI_SCORE"));
        assertEquals(0, rowCount(target, "OTHER.AI_SCORE"));
    }

    @Test
    void explicitOtherSchemaTokenExecutesAgainstResolvedQualifiedTable() throws Exception {
        Target target = newTarget(true);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(target.catalog(), "OTHER", "AI_SCORE")),
            List.of(DataOperation.INSERT));
        String body = """
            {
              "requestId": "req-other",
              "operation": "INSERT",
              "catalog": "%s",
              "schema": "OTHER",
              "table": "AI_SCORE",
              "rows": [{"CODE": "other1", "USER_ID": 7}]
            }
            """.formatted(target.catalog());

        dispatch(startAsync(token.raw(), body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.table").value("AI_SCORE"));
        assertEquals(0, rowCount(target, "AI_SCORE"));
        assertEquals(1, rowCount(target, "OTHER.AI_SCORE"));
    }

    @Test
    void insertShapeAndColumnRulesRejectInvalidRows() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));

        String missingRequired = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1"}]}
            """;
        dispatch(startAsync(token.raw(), missingRequired))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("缺少必填列: USER_ID"));

        String generatedId = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"ID":1,"CODE":"c1","USER_ID":1}]}
            """;
        dispatch(startAsync(token.raw(), generatedId))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("列不可写入: ID"));

        String unknownColumn = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1","USER_ID":1,"NOPE":"x"}]}
            """;
        dispatch(startAsync(token.raw(), unknownColumn))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("UNKNOWN_COLUMN"));

        String differentSets = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[
              {"CODE":"c1","USER_ID":1,"SUMMARY":"a"},
              {"CODE":"c2","USER_ID":2}
            ]}
            """;
        dispatch(startAsync(token.raw(), differentSets))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void tokenScopeUnsupportedOperationAndStrictParserAreEnforced() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken insertToken = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));
        CreatedToken selectOnlyToken = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.SELECT));

        dispatch(startAsync(insertToken.raw(), """
            {"operation":"SELECT","table":"AI_SCORE","columns":["USER_ID"]}
            """))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("CAPABILITY_UNSUPPORTED"));

        dispatch(startAsync(selectOnlyToken.raw(), """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1","USER_ID":1}]}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        dispatch(startAsync(insertToken.raw(), """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1","USER_ID":1}],"extra":1}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void admissionAuthContentTypeAndRevokedTokenAreRejected() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));
        String body = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1","USER_ID":1}]}
            """;

        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.TEXT_PLAIN)
                .content(body))
            .andExpect(status().isUnsupportedMediaType())
            .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));

        mockMvc.perform(post("/api/v1/data")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        tokenService.revoke(token.id());
        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void requestIdValidationRejectsBlankAndTooLongValues() throws Exception {
        Target target = newTarget(false);
        long dataSourceId = createDataSource(target, WritePolicy.REQUIRE_TRANSACTION);
        CreatedToken token = createToken(
            dataSourceId,
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT));

        dispatch(startAsync(token.raw(), """
            {"requestId":"","operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1","USER_ID":1}]}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        String longId = "x".repeat(129);
        dispatch(startAsync(token.raw(), """
            {"requestId":"%s","operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"c1","USER_ID":1}]}
            """.formatted(longId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    private ResultActions dispatch(MvcResult initial) throws Exception {
        return mockMvc.perform(asyncDispatch(initial));
    }

    private MvcResult startAsync(String token, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
    }

    private CreatedToken createToken(
        long dataSourceId,
        List<TableIdentity> allowedTables,
        List<DataOperation> operations
    ) {
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            "data-test-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            allowedTables,
            operations,
            true,
            null));
        return new CreatedToken(created.token(), Long.parseLong(created.tokenInfo().id()));
    }

    private long createDataSource(Target target, WritePolicy policy) {
        var h2 = driverRepository.findByCode("h2").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "data-test-ds-" + UUID.randomUUID(),
            "h2",
            h2.id(),
            target.url(),
            "sa",
            "",
            policy,
            5,
            0,
            5,
            3000,
            null,
            true,
            0,
            null,
            null));
    }

    private Target newTarget(boolean otherSchema) throws Exception {
        String name = "data_test_" + UUID.randomUUID().toString().replace("-", "");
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

    private static int rowCount(Target target, String table) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private record Target(String url, String catalog, String schema) {
    }

    private record CreatedToken(String raw, long id) {
    }
}
