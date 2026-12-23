package com.harrystation.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.SelectSqlExecutor;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.grant.DataSourceGrantRevokeRequest;
import com.harrystation.ingest.grant.DataSourceGrantUpdateRequest;
import com.harrystation.ingest.token.ApiTokenRequest;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;

class Step4QueueRecheckTests extends Step4TestSupport {

    @MockitoSpyBean
    private DataExecutionPool executionPool;

    @MockitoSpyBean
    private DataSourceRegistry dataSourceRegistry;

    @MockitoSpyBean
    private SelectSqlExecutor selectExecutor;

    private final AtomicReference<Runnable> queued = new AtomicReference<>();

    @BeforeEach
    void resetSpies() {
        reset(executionPool, dataSourceRegistry, selectExecutor);
        queued.set(null);
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
    }

    @Test
    void queuedUserInsertRejectsGrantRevokeBeforeTargetAccess() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startData(fixture.token().raw(), insertBody("queued-revoke"));
        grantService.revoke(fixture.grantId(), new DataSourceGrantRevokeRequest(0L));
        clearInvocations(dataSourceRegistry);
        queued.get().run();
        finish(initial)
            .andExpect(status().isUnauthorized())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                .value("UNAUTHENTICATED"));
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        assertEquals(0, rowCount(target, "AI_SCORE"));
    }

    @Test
    void queuedUserInsertRejectsGrantEditBeforeTargetAccess() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startData(fixture.token().raw(), insertBody("queued-grant-edit"));
        grantService.update(fixture.grantId(), new DataSourceGrantUpdateRequest(
            List.of(table()), List.of(DataOperation.SELECT), false, 0L));
        clearInvocations(dataSourceRegistry);
        queued.get().run();
        finish(initial).andExpect(status().isUnauthorized());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        assertEquals(0, rowCount(target, "AI_SCORE"));
    }

    @Test
    void queuedUserInsertRejectsOwnerDisableBeforeTargetAccess() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startData(fixture.token().raw(), insertBody("queued-disable"));
        userService.update(fixture.user().id(), "USER", false, adminActorId());
        clearInvocations(dataSourceRegistry);
        queued.get().run();
        finish(initial).andExpect(status().isUnauthorized());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        assertEquals(0, rowCount(target, "AI_SCORE"));
    }

    @Test
    void queuedUserInsertRejectsDataSourceOperationShrink() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startData(fixture.token().raw(), insertBody("queued-ds-shrink"));
        dataSourceService.update(Long.parseLong(fixture.dataSource().id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.SELECT), true));
        clearInvocations(dataSourceRegistry);
        queued.get().run();
        finish(initial)
            .andExpect(status().isForbidden())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                .value("FORBIDDEN"));
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        assertEquals(0, rowCount(target, "AI_SCORE"));
    }

    @Test
    void queuedUserInsertRejectsTokenConfigurationChange() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startData(fixture.token().raw(), insertBody("queued-token-update"));
        tokenService.update(fixture.token().id(), new ApiTokenRequest(
            "updated-user-token",
            Long.parseLong(fixture.dataSource().id()),
            "json",
            List.of(table()),
            List.of(DataOperation.SELECT),
            true,
            null,
            true));
        clearInvocations(dataSourceRegistry);
        queued.get().run();
        finish(initial).andExpect(status().isForbidden());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        assertEquals(0, rowCount(target, "AI_SCORE"));
    }

    @Test
    void queuedUserTableInfoRejectsGrantRevoke() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startTableInfo(fixture.token().raw(), """
            {"requestId":"queued-ti-grant","table":"AI_SCORE","includeSample":false}
            """);
        grantService.revoke(fixture.grantId(), new DataSourceGrantRevokeRequest(0L));
        clearInvocations(dataSourceRegistry, selectExecutor);
        queued.get().run();
        finish(initial).andExpect(status().isUnauthorized());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        verify(selectExecutor, never()).execute(any(), any(), any());
    }

    @Test
    void queuedUserTableInfoRejectsDataSourceTableInfoShrink() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startTableInfo(fixture.token().raw(), """
            {"requestId":"queued-ti-shrink","table":"AI_SCORE","includeSample":false}
            """);
        dataSourceService.update(Long.parseLong(fixture.dataSource().id()), new DataSourceRequest(
            null, null, null, null, null, null, 0L, null, null, null, null, null,
            null, null, List.of(DataOperation.SELECT), false));
        clearInvocations(dataSourceRegistry, selectExecutor);
        queued.get().run();
        finish(initial).andExpect(status().isForbidden());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        verify(selectExecutor, never()).execute(any(), any(), any());
    }

    @Test
    void queuedUserTableInfoRejectsTokenTableInfoChange() throws Exception {
        Target target = newTarget(false);
        UserTokenFixture fixture = userFixture(target);
        MvcResult initial = startTableInfo(fixture.token().raw(), """
            {"requestId":"queued-ti-token","table":"AI_SCORE","includeSample":false}
            """);
        tokenService.update(fixture.token().id(), new ApiTokenRequest(
            "updated-user-token-tableinfo",
            Long.parseLong(fixture.dataSource().id()),
            "json",
            List.of(table()),
            List.of(DataOperation.SELECT),
            true,
            null,
            false));
        clearInvocations(dataSourceRegistry, selectExecutor);
        queued.get().run();
        finish(initial).andExpect(status().isForbidden());
        verify(dataSourceRegistry, never()).getConnection(Long.parseLong(fixture.dataSource().id()));
        verify(selectExecutor, never()).execute(any(), any(), any());
    }

    private UserTokenFixture userFixture(Target target) {
        return createUserTokenFixture(
            target,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true,
            List.of(DataOperation.INSERT, DataOperation.SELECT),
            true);
    }
}
