package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.token.ApiTokenAuthenticator;
import com.harrystation.ingest.token.ApiTokenRecord;
import com.harrystation.ingest.token.AuthenticatedApiToken;
import com.harrystation.ingest.token.RuntimeAuthorizationService;
import com.harrystation.ingest.token.RuntimeTokenAuthorization;
import com.harrystation.ingest.token.TableIdentity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

class Step4RuntimeAuthorizationTests extends Step4TestSupport {

    @Autowired
    private ApiTokenAuthenticator tokenAuthenticator;

    @Autowired
    private RuntimeAuthorizationService runtimeAuthorizationService;

    @Test
    void adminTokenObeysCurrentDataSourceOperationAndTableInfoLimits() throws Exception {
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

        finish(startData(token.raw(), selectBody()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.operation").value("SELECT"));

        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.INSERT), false));

        finish(startData(token.raw(), selectBody()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        finish(startData(token.raw(), insertBody("admin-insert")))
            .andExpect(status().isOk());
    }

    @Test
    void userTokenRequiresEnabledOwnerCurrentGrantVersionAndGrantTableIntersection() throws Exception {
        Target target = newTarget(true);
        UserTokenFixture fixture = createUserTokenFixture(
            target,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            false,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            false,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            false);

        finish(startData(fixture.token().raw(), selectBody()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.operation").value("SELECT"));

        jdbcTemplate.update("UPDATE sys_user SET enabled = FALSE WHERE id = ?", fixture.user().id());
        finish(startData(fixture.token().raw(), selectBody()))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        jdbcTemplate.update("UPDATE sys_user SET enabled = TRUE WHERE id = ?", fixture.user().id());
        finish(startData(fixture.token().raw(), selectBody()))
            .andExpect(status().isOk());

        UserTokenFixture versionFixture = createUserTokenFixture(
            target,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false);
        jdbcTemplate.update(
            "UPDATE data_source_grant SET version = version + 1 WHERE id = ?",
            versionFixture.grantId());
        finish(startData(versionFixture.token().raw(), selectBody()))
            .andExpect(status().isUnauthorized());

        UserTokenFixture tableFixture = createUserTokenFixture(
            target,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false);
        jdbcTemplate.update(
            "UPDATE api_token SET allowed_tables_json = ? WHERE id = ?",
            objectMapper.writeValueAsString(List.of(new TableIdentity(null, "OTHER", "AI_SCORE"))),
            tableFixture.token().id());
        finish(startData(tableFixture.token().raw(), """
            {"operation":"SELECT","table":"AI_SCORE","schema":"OTHER","columns":["ID"],"limit":10}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        finish(startData(tableFixture.token().raw(), """
            {"operation":"SELECT","table":"ai_score","columns":["ID"],"limit":10}
            """))
            .andExpect(status().isForbidden());
    }

    @Test
    void userTokenGrantRevokeAndRolePromotionDoNotExpandTheToken() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = createUserTokenFixture(
            target,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false);
        userService.update(fixture.user().id(), "ADMIN", true, adminActorId());
        RuntimeTokenAuthorization authorization = runtimeAuthorizationService.authorize(
            tokenAuthenticator.authenticate(fixture.token().raw()));
        assertEquals("USER", authorization.token().record().ownerType());
        assertEquals(fixture.user().id(), authorization.token().record().ownerUserId());
        assertEquals(1, authorization.effectiveOperations().size());
        finish(startData(fixture.token().raw(), selectBody()))
            .andExpect(status().isOk());

        jdbcTemplate.update(
            "UPDATE data_source_grant SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?",
            fixture.grantId());
        finish(startData(fixture.token().raw(), selectBody()))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void unknownOwnerAndMalformedGrantConfigurationFailClosed() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            true);
        CreatedToken admin = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            false);
        AuthenticatedApiToken authenticated = tokenAuthenticator.authenticate(admin.raw());
        ApiTokenRecord record = authenticated.record();
        ApiTokenRecord unknownOwner = new ApiTokenRecord(
            record.id(),
            record.name(),
            record.dataSourceId(),
            record.inputPluginCode(),
            record.tokenHash(),
            record.tokenPrefix(),
            record.allowedTablesJson(),
            record.allowedOperationsJson(),
            record.enabled(),
            record.expiresAt(),
            record.revokedAt(),
            record.lastUsedAt(),
            record.createdAt(),
            record.updatedAt(),
            "OTHER",
            null,
            null,
            null,
            record.allowTableInfo());
        ApiException unknown = assertThrows(
            ApiException.class,
            () -> runtimeAuthorizationService.authorize(new AuthenticatedApiToken(
                unknownOwner,
                authenticated.allowedTables(),
                authenticated.allowedOperations(),
                authenticated.plugin())));
        assertEquals(HttpStatus.UNAUTHORIZED, unknown.getStatus());

        UserTokenFixture fixture = createUserTokenFixture(
            target,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false,
            List.of(DataOperation.SELECT),
            false);
        String originalGrantTables = jdbcTemplate.queryForObject(
            "SELECT allowed_tables_json FROM data_source_grant WHERE id = ?",
            String.class,
            fixture.grantId());
        try {
            jdbcTemplate.update(
                "UPDATE data_source_grant SET allowed_tables_json = 'not-json' WHERE id = ?",
                fixture.grantId());
            ApiException malformed = assertThrows(
                ApiException.class,
                () -> runtimeAuthorizationService.authorize(
                    tokenAuthenticator.authenticate(fixture.token().raw())));
            assertEquals(HttpStatus.UNAUTHORIZED, malformed.getStatus());
            var page = tokenService.page(
                1, 20, null, null, null, Long.parseLong(fixture.dataSource().id()), null, null);
            var response = page.items().stream()
                .filter(item -> item.id().equals(Long.toString(fixture.token().id())))
                .findFirst()
                .orElseThrow();
            assertTrue(response.effectiveAllowedOperations().isEmpty());
            assertFalse(response.effectiveAllowTableInfo());
        } finally {
            jdbcTemplate.update(
                "UPDATE data_source_grant SET allowed_tables_json = ? WHERE id = ?",
                originalGrantTables,
                fixture.grantId());
        }
    }

    @Test
    void disabledDataSourceIsRejectedBeforeAnyTargetAccess() throws Exception {
        Target target = newTarget(false);
        DataSourceResponse dataSource = createDataSource(
            target,
            List.of(DataOperation.SELECT),
            false);
        CreatedToken token = createAdminToken(
            Long.parseLong(dataSource.id()),
            List.of(table()),
            List.of(DataOperation.SELECT),
            false);
        dataSourceService.update(Long.parseLong(dataSource.id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, false, null, null));
        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(selectBody()))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DATASOURCE_UNAVAILABLE"));
    }
}
