package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.SelectSqlExecutor;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.token.TableIdentity;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

class TableInfoApiTests extends Step4TestSupport {

    @MockitoSpyBean
    private SelectSqlExecutor selectExecutor;

    @MockitoSpyBean
    private DataSourceRegistry dataSourceRegistry;

    @Autowired
    private SystemConfigService configService;

    @Test
    void compositePrimaryKeysFollowKeySequenceInsteadOfColumnOrder() throws Exception {
        Target target = newTarget(false);
        try (var connection = java.sql.DriverManager.getConnection(target.url(), "sa", "");
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE AI_SCORE");
            statement.execute("CREATE TABLE AI_SCORE (A INT NOT NULL, B INT, C INT NOT NULL, PRIMARY KEY (C, A))");
        }
        DataSourceResponse source = createDataSource(target, List.of(), true);
        CreatedToken token = createAdminToken(Long.parseLong(source.id()), List.of(table()), List.of(), true);
        finish(startTableInfo(token.raw(), "{\"table\":\"AI_SCORE\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.primaryKeys").value(Matchers.contains("C", "A")))
            .andExpect(jsonPath("$.data.columns[0].primaryKey").value(true))
            .andExpect(jsonPath("$.data.columns[1].primaryKey").value(false))
            .andExpect(jsonPath("$.data.columns[2].primaryKey").value(true))
            .andExpect(jsonPath("$.data.ddl").value(Matchers.containsString("PRIMARY KEY (\"C\", \"A\")")));
    }

    @Test
    void tableWithoutPrimaryKeyReturnsEmptyArrayAndNoPrimaryKeyClause() throws Exception {
        Target target = newTarget(false);
        try (var connection = java.sql.DriverManager.getConnection(target.url(), "sa", "");
             var statement = connection.createStatement()) {
            statement.execute("DROP TABLE AI_SCORE");
            statement.execute("CREATE TABLE AI_SCORE (A INT, B INT)");
        }
        DataSourceResponse source = createDataSource(target, List.of(), true);
        CreatedToken token = createAdminToken(Long.parseLong(source.id()), List.of(table()), List.of(), true);
        finish(startTableInfo(token.raw(), "{\"table\":\"AI_SCORE\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.primaryKeys").isEmpty())
            .andExpect(jsonPath("$.data.columns[0].primaryKey").value(false))
            .andExpect(jsonPath("$.data.ddl").value(Matchers.not(Matchers.containsString("PRIMARY KEY"))));
    }
    @BeforeEach
    void resetSpies() {
        reset(selectExecutor, dataSourceRegistry);
    }

    @Test
    void adminTableInfoReturnsStructureFallbackDdlAndLogsWithoutSampleQuery() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true);
        clearInvocations(selectExecutor, dataSourceRegistry);

        MvcResult initial = startTableInfo(token.raw(), """
            {"requestId":"ti-admin","table":"AI_SCORE","includeSample":false}
            """);
        finish(initial)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.requestId").value("ti-admin"))
            .andExpect(jsonPath("$.data.operation").value("TABLE_INFO"))
            .andExpect(jsonPath("$.data.table.table").value("AI_SCORE"))
            .andExpect(jsonPath("$.data.table.type").value("BASE TABLE"))
            .andExpect(jsonPath("$.data.columns.length()").value(7))
            .andExpect(jsonPath("$.data.columns[0].primaryKey").value(true))
            .andExpect(jsonPath("$.data.primaryKeys[0]").value("ID"))
            .andExpect(jsonPath("$.data.ddl").value(Matchers.containsString("CREATE TABLE")))
            .andExpect(jsonPath("$.data.ddlSource").value("JDBC_METADATA"))
            .andExpect(jsonPath("$.data.ddlExact").value(false))
            .andExpect(jsonPath("$.data.includeSample").value(false))
            .andExpect(jsonPath("$.data.sample").value(Matchers.nullValue()))
            .andExpect(jsonPath("$.data.effectivePermissions.allowTableInfo").value(true))
            .andExpect(jsonPath("$.data.effectivePermissions.allowedOperations[0]").value("INSERT"))
            .andExpect(jsonPath("$.data.effectivePermissions.allowedTables[0].table").value("AI_SCORE"));
        verify(selectExecutor, never()).execute(any(), any(), any());
        verify(dataSourceRegistry, times(1)).getConnection(Long.parseLong(dataSource.id()));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM data_call_log WHERE operation = 'TABLE_INFO' AND token_id = ? "
                + "AND request_id = 'ti-admin' AND status = 'SUCCESS' AND returned_rows = 0 "
                + "AND table_name = 'AI_SCORE' AND safe_error_message IS NULL",
            token.id()));
        assertEquals(0, count(
            "SELECT COUNT(*) FROM admin_audit_log WHERE object_type = 'api_token' AND object_id = ?",
            Long.toString(token.id())));
        assertEquals(0, count(
            "SELECT COUNT(*) FROM api_token WHERE id = ? AND last_used_at IS NOT NULL", token.id()));
    }

    @Test
    void samplesAreEmptyAtTenAndCappedAtTenWithTruncation() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            true);
        clearInvocations(selectExecutor);

        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-empty","table":"AI_SCORE","includeSample":true}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.includeSample").value(true))
            .andExpect(jsonPath("$.data.sample.rows.length()").value(0))
            .andExpect(jsonPath("$.data.sample.returnedRows").value(0))
            .andExpect(jsonPath("$.data.sample.truncated").value(false));

        insertRows(target, 10);
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-ten","table":"AI_SCORE","includeSample":true}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sample.rows.length()").value(10))
            .andExpect(jsonPath("$.data.sample.returnedRows").value(10))
            .andExpect(jsonPath("$.data.sample.truncated").value(false));

        insertRows(target, 1);
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-eleven","table":"AI_SCORE","includeSample":true}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.sample.rows.length()").value(10))
            .andExpect(jsonPath("$.data.sample.returnedRows").value(10))
            .andExpect(jsonPath("$.data.sample.truncated").value(true));

        verify(selectExecutor, times(3)).execute(any(), any(), any());
        assertEquals(11, rowCount(target, "AI_SCORE"));
        assertEquals(3, count(
            "SELECT COUNT(*) FROM data_call_log WHERE operation = 'TABLE_INFO' AND token_id = ? "
                + "AND status = 'SUCCESS'",
            token.id()));
        assertEquals(1, count(
            "SELECT COUNT(*) FROM data_call_log WHERE operation = 'TABLE_INFO' AND token_id = ? "
                + "AND request_id = 'ti-eleven' AND returned_rows = 10",
            token.id()));
    }

    @Test
    void tableInfoOnlyCannotSampleAndSelectAloneCannotDescribe() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse tableInfoOnly = createDataSource(target, List.of(), true);
        CreatedToken onlyToken = createAdminToken(
            Long.parseLong(tableInfoOnly.id()),
            List.of(table()),
            List.of(),
            true);
        finish(startTableInfo(onlyToken.raw(), """
            {"requestId":"ti-only","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.effectivePermissions.allowedOperations.length()").value(0))
            .andExpect(jsonPath("$.data.effectivePermissions.allowTableInfo").value(true));
        clearInvocations(selectExecutor, dataSourceRegistry);
        finish(startTableInfo(onlyToken.raw(), """
            {"requestId":"ti-only-sample","table":"AI_SCORE","includeSample":true}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verify(selectExecutor, never()).execute(any(), any(), any());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(tableInfoOnly.id()));
        finish(startData(onlyToken.raw(), selectBody()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        DataSourceResponse selectOnly = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            false);
        CreatedToken selectToken = createAdminToken(
            Long.parseLong(selectOnly.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            false);
        clearInvocations(dataSourceRegistry);
        finish(startTableInfo(selectToken.raw(), """
            {"requestId":"ti-no-describe","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(selectOnly.id()));
    }

    @Test
    void missingAndCrossSchemaTablesShareSafe403AndCaseResolves() throws Exception {
        Target target = newTarget(true);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            true);

        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-missing","table":"NO_SUCH","includeSample":false}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"))
            .andExpect(jsonPath("$.message").value("表不存在或无权访问"));
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-other","table":"AI_SCORE","schema":"OTHER","includeSample":false}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"))
            .andExpect(jsonPath("$.message").value("表不存在或无权访问"));
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-wrong-catalog","table":"AI_SCORE","catalog":"WRONG","includeSample":false}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.message").value("表不存在或无权访问"));
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-case","table":"ai_score","includeSample":false}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.table.table").value("AI_SCORE"));
    }

    @Test
    void userTableInfoObeysGrantDataAndRuntimeInvalidation() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = createUserTokenFixture(
            target,
            List.of(DataOperation.SELECT),
            true,
            List.of(DataOperation.SELECT),
            true,
            List.of(DataOperation.SELECT),
            true);
        finish(startTableInfo(fixture.token().raw(), """
            {"requestId":"ti-user","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.effectivePermissions.allowTableInfo").value(true))
            .andExpect(jsonPath("$.data.effectivePermissions.allowedTables[0].table").value("AI_SCORE"));

        dataSourceService.update(Long.parseLong(fixture.dataSource().id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.SELECT), false));
        finish(startTableInfo(fixture.token().raw(), """
            {"requestId":"ti-user-ds","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isForbidden());
        dataSourceService.update(Long.parseLong(fixture.dataSource().id()), new DataSourceRequest(
            null, null, null, null, null, null, 1L, null, null, null, null, null,
            null, null, List.of(DataOperation.SELECT), true));

        jdbcTemplate.update(
            "UPDATE data_source_grant SET allow_table_info = FALSE WHERE id = ?",
            fixture.grantId());
        finish(startTableInfo(fixture.token().raw(), """
            {"requestId":"ti-user-grant","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isForbidden());
        jdbcTemplate.update(
            "UPDATE data_source_grant SET allow_table_info = TRUE WHERE id = ?",
            fixture.grantId());

        jdbcTemplate.update(
            "UPDATE data_source_grant SET version = version + 1 WHERE id = ?",
            fixture.grantId());
        finish(startTableInfo(fixture.token().raw(), """
            {"requestId":"ti-user-version","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        jdbcTemplate.update(
            "UPDATE sys_user SET enabled = FALSE WHERE id = ?",
            fixture.user().id());
        finish(startTableInfo(fixture.token().raw(), """
            {"requestId":"ti-user-disabled","table":"AI_SCORE","includeSample":false}
            """))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void strictJsonAuthAndContentTypeBoundaries() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            true);
        String adminJwt = adminAccessToken();

        mockMvc.perform(post("/api/v1/table-info")
                .contentType(MediaType.APPLICATION_JSON)
                .content(tableInfoBody(false)))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + adminJwt)
                .contentType(MediaType.APPLICATION_JSON)
                .content(tableInfoBody(false)))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/table-info")
                .header("X-API-Key", "ak_legacy")
                .contentType(MediaType.APPLICATION_JSON)
                .content(tableInfoBody(false)))
            .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.TEXT_PLAIN)
                .content(tableInfoBody(false)))
            .andExpect(status().isUnsupportedMediaType());

        finish(startTableInfo(token.raw(), "{"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE","operation":"SELECT"}
            """))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE","columns":["ID"]}
            """))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE","table":"OTHER"}
            """))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE"}{"trailing":true}
            """))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE","includeSample":"true"}
            """))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE","includeSample":null}
            """))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), "{}"))
            .andExpect(status().isBadRequest());
        finish(startTableInfo(token.raw(), """
            {"table":"AI_SCORE","requestId":"%s"}
            """.formatted("x".repeat(129))))
            .andExpect(status().isBadRequest());

        ByteArrayOutputStream invalidUtf8 = new ByteArrayOutputStream();
        invalidUtf8.write("{\"table\":\"".getBytes(StandardCharsets.UTF_8));
        invalidUtf8.write(0xC3);
        invalidUtf8.write(0x28);
        invalidUtf8.write("\"}".getBytes(StandardCharsets.UTF_8));
        MvcResult initial = mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(invalidUtf8.toByteArray()))
            .andExpect(request().asyncStarted())
            .andReturn();
        finish(initial)
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void unsupportedSampleTypesAndWholeResponseBudgetFailSafely() throws Exception {
        Target target = newTarget(false);
        targetExecute(target, """
            CREATE TABLE BLOB_TABLE (
                ID BIGINT PRIMARY KEY,
                PAYLOAD BLOB
            )
            """);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(new TableIdentity(null, null, "BLOB_TABLE")),
            List.of(DataOperation.SELECT),
            true);

        clearInvocations(selectExecutor);
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-blob-sample","table":"BLOB_TABLE","includeSample":true}
            """))
            .andExpect(status().isUnprocessableEntity())
            .andExpect(jsonPath("$.code").value("TYPE_UNSUPPORTED"));
        verify(selectExecutor, never()).execute(any(), any(), any());
        finish(startTableInfo(token.raw(), """
            {"requestId":"ti-blob-describe","table":"BLOB_TABLE","includeSample":false}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.columns[1].columnName").value("PAYLOAD"));

        String original = configService.getString(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "5242880");
        try {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "300"),
                "test");
            finish(startTableInfo(token.raw(), """
                {"requestId":"ti-budget","table":"BLOB_TABLE","includeSample":false}
                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("RESPONSE_TOO_LARGE"));
        } finally {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, original),
                "test");
        }
    }

    @Test
    void disabledDataSourceIsRejectedBeforeTableInfoExecution() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            true);
        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, false, null, null));
        mockMvc.perform(post("/api/v1/table-info")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(tableInfoBody(false)))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DATASOURCE_UNAVAILABLE"));
    }

    private void insertRows(Target target, int count) throws Exception {
        StringBuilder sql = new StringBuilder("INSERT INTO AI_SCORE (CODE, USER_ID) VALUES ");
        String prefix = "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sql.append(",");
            }
            sql.append("('").append(prefix).append('-').append(i).append("',")
                .append(i + 1).append(")");
        }
        targetExecute(target, sql.toString());
    }
}
