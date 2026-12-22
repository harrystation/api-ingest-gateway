package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.auth.AuthTestSupport;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class DataQueueTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private com.harrystation.ingest.apikey.ApiKeyRepository legacyKeys;
    @Autowired
    private com.harrystation.ingest.datasource.DataSourceRegistry managedSources;
    @Autowired
    private SystemConfigService configService;
    @Autowired
    private DataIntakeAdmission intakeAdmission;
    @Autowired
    private DataBodyBudget bodyBudget;
    @Autowired
    private DataPlaneMetrics metrics;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private DataSourceService dataSourceService;
    @MockitoSpyBean
    private DataExecutionPool executionPool;

    @Test
    void workerRechecksTokenAfterQueueAndRejectsRevokedToken() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target);
        CreatedToken token = createToken(dataSourceId);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String body = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"queued","USER_ID":1}]}
            """;

        MvcResult initial = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertNotNull(queued.get());

        tokenService.revoke(token.id());
        queued.get().run();

        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertEquals(0, rowCount(target));
    }

    @Test
    void workerRejectsTokenBoundToChangedDataSource() throws Exception {
        Target firstTarget = newTarget();
        Target secondTarget = newTarget();
        long firstDataSourceId = createDataSource(firstTarget);
        long secondDataSourceId = createDataSource(secondTarget);
        CreatedToken token = createToken(firstDataSourceId);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String body = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"queued","USER_ID":1}]}
            """;

        MvcResult initial = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertNotNull(queued.get());

        tokenService.update(token.id(), new ApiTokenRequest(
            token.name(),
            secondDataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.INSERT),
            true,
            null));
        queued.get().run();

        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TOKEN_CONFIG_CHANGED"));
        assertEquals(0, rowCount(firstTarget));
        assertEquals(0, rowCount(secondTarget));
    }

    @Test
    void queueFullReturns429AndRetryAfter() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target);
        CreatedToken token = createToken(dataSourceId);
        doThrow(new ApiException(
            HttpStatus.TOO_MANY_REQUESTS,
            "DATA_QUEUE_FULL",
            "数据执行队列已满，请稍后重试",
            null,
            null,
            3,
            null))
            .when(executionPool).submit(any(DataRequestTask.class));
        String body = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"queued","USER_ID":1}]}
            """;

        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "3"))
            .andExpect(jsonPath("$.code").value("DATA_QUEUE_FULL"));

        assertEquals(0, rowCount(target));
    }

    @Test
    void timedOutQueuedRequestCannotWriteAfterWorkerResumes() throws Exception {
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target));
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> { queued.set(invocation.getArgument(0)); return null; })
            .when(executionPool).execute(any(Runnable.class));
        MvcResult initial = mockMvc.perform(post("/api/v1/data")
            .header("Authorization", "Bearer " + token.raw()).contentType(MediaType.APPLICATION_JSON)
            .content("{\"operation\":\"INSERT\",\"table\":\"AI_SCORE\",\"rows\":[{\"CODE\":\"late\",\"USER_ID\":1}]}"))
            .andExpect(request().asyncStarted()).andReturn();
        var async = (org.springframework.mock.web.MockAsyncContext) initial.getRequest().getAsyncContext();
        for (var listener : async.getListeners()) listener.onTimeout(new jakarta.servlet.AsyncEvent(async));
        queued.get().run();
        mockMvc.perform(asyncDispatch(initial)).andExpect(status().isGatewayTimeout())
            .andExpect(jsonPath("$.code").value("TARGET_TIMEOUT"));
        assertEquals(0, rowCount(target));
    }

    @Test
    void legacyTimedOutQueuedRequestCannotWriteAndKeepsNumericCode() throws Exception {
        Target target = newTarget();
        long source = createDataSource(target);
        String raw = "ak_" + UUID.randomUUID();
        legacyKeys.insert(new com.harrystation.ingest.apikey.ApiKeyRecord(null,
            "timeout-"+UUID.randomUUID(),source,
            com.harrystation.ingest.common.TokenUtil.sha256Hex(raw),raw.substring(0,12),
            "AI_SCORE",true,null,null));
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> { queued.set(invocation.getArgument(0)); return null; })
            .when(executionPool).execute(any(Runnable.class));
        MvcResult initial = mockMvc.perform(post("/api/insert").header("X-API-Key",raw)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"table\":\"AI_SCORE\",\"insert_data\":{\"CODE\":\"late\",\"USER_ID\":1}}"))
            .andExpect(request().asyncStarted()).andReturn();
        var async=(org.springframework.mock.web.MockAsyncContext)initial.getRequest().getAsyncContext();
        for(var listener:async.getListeners()) listener.onTimeout(new jakarta.servlet.AsyncEvent(async));
        queued.get().run();
        mockMvc.perform(asyncDispatch(initial)).andExpect(status().isGatewayTimeout())
            .andExpect(jsonPath("$.code").value(504));
        assertEquals(0,rowCount(target));
    }

    @Test
    void queuedUpdateRejectsRevokedToken() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target);
        insertRow(target, "queued-update", 1);
        CreatedToken token = createToken(dataSourceId, List.of(DataOperation.UPDATE));
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String body = """
            {"operation":"UPDATE","table":"AI_SCORE","values":{"USER_ID":2},
             "where":[{"column":"CODE","op":"eq","value":"queued-update"}]}
            """;

        MvcResult initial = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertNotNull(queued.get());

        tokenService.revoke(token.id());
        queued.get().run();

        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertEquals(1L, userId(target, "queued-update"));
    }

    @Test
    void queuedUpdateRechecksChangedOperationScope() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target);
        insertRow(target, "queued-update", 1);
        CreatedToken token = createToken(dataSourceId, List.of(DataOperation.UPDATE));
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String body = """
            {"operation":"UPDATE","table":"AI_SCORE","values":{"USER_ID":2},
             "where":[{"column":"CODE","op":"eq","value":"queued-update"}]}
            """;

        MvcResult initial = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertNotNull(queued.get());

        tokenService.update(token.id(), new ApiTokenRequest(
            token.name(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            List.of(DataOperation.SELECT),
            true,
            null));
        queued.get().run();

        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        assertEquals(1L, userId(target, "queued-update"));
    }

    @Test
    void timedOutQueuedUpdateCannotWriteAfterWorkerResumes() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target);
        insertRow(target, "queued-update", 1);
        CreatedToken token = createToken(dataSourceId, List.of(DataOperation.UPDATE));
        AtomicReference<Runnable> queued = new AtomicReference<>();
        doAnswer(invocation -> {
            queued.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String body = """
            {"operation":"UPDATE","table":"AI_SCORE","values":{"USER_ID":2},
             "where":[{"column":"CODE","op":"eq","value":"queued-update"}]}
            """;

        MvcResult initial = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertNotNull(queued.get());
        var async = (org.springframework.mock.web.MockAsyncContext) initial.getRequest().getAsyncContext();
        for (var listener : async.getListeners()) {
            listener.onTimeout(new jakarta.servlet.AsyncEvent(async));
        }
        queued.get().run();

        mockMvc.perform(asyncDispatch(initial))
            .andExpect(status().isGatewayTimeout())
            .andExpect(jsonPath("$.code").value("TARGET_TIMEOUT"));
        assertEquals(1L, userId(target, "queued-update"));
    }

    @Test
    void abortedManagedConnectionIsEvictedWithoutCommittingWork() throws Exception {
        Target target=newTarget(); long id=createDataSource(target);
        Connection broken=managedSources.getConnection(id);
        broken.setAutoCommit(false);
        try(var statement=broken.createStatement()) {
            statement.executeUpdate("INSERT INTO AI_SCORE(CODE,USER_ID) VALUES('uncommitted',1)");
        }
        broken.abort(Runnable::run);
        broken.close();
        try(var replacement=managedSources.getConnection(id);
            var statement=replacement.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM AI_SCORE")) {
            rows.next();assertEquals(0,rows.getInt(1));
        }
    }

    @Test
    void drainingRejectsNewRequestsInBothResponseFormats() throws Exception {
        doThrow(new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "SERVICE_DRAINING",
            "服务正在停机，暂不接收数据请求",
            null,
            null,
            1,
            null))
            .when(executionPool).ensureAdmissionOpen();
        mockMvc.perform(post("/api/v1/data"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("SERVICE_DRAINING"));
        mockMvc.perform(post("/api/insert"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value(503));
    }

    @Test
    void disablingDataSourceCancelsQueuedTaskAndRejectsNewRequest() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target, 1);
        CreatedToken token = createToken(dataSourceId);
        List<Runnable> workers = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            workers.add(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));

        MvcResult first = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"disable-first","USER_ID":1}]}
                    """))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertEquals(1, workers.size());
        MvcResult queued = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"disable-queued","USER_ID":2}]}
                    """))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertEquals(1, executionPool.queuedTaskCount());

        DataSourceRecord current = dataSourceRepository.findById(dataSourceId).orElseThrow();
        dataSourceService.update(dataSourceId, new DataSourceRequest(
            null, null, null, null, null, null, current.version(),
            null, null, null, null, null, null, false));

        mockMvc.perform(asyncDispatch(queued))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DATASOURCE_UNAVAILABLE"));
        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"disable-new","USER_ID":3}]}
                    """))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DATASOURCE_UNAVAILABLE"));

        workers.get(0).run();
        mockMvc.perform(asyncDispatch(first))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DATASOURCE_UNAVAILABLE"));
        assertEquals(0, rowCount(target));
    }

    @Test
    void managementApiRespondsWhileDataWorkerIsHeld() throws Exception {
        jdbcTemplate.update(
            "UPDATE sys_user SET must_change_password = FALSE WHERE username = 'admin'");
        AuthTestSupport.Session admin = AuthTestSupport.login(
            mockMvc, objectMapper, "admin", "admin");
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target));
        AtomicReference<Runnable> held = new AtomicReference<>();
        doAnswer(invocation -> {
            held.set(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));

        MvcResult first = mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"operation":"INSERT","table":"AI_SCORE",
                     "rows":[{"CODE":"held","USER_ID":1}]}
                    """))
            .andExpect(request().asyncStarted())
            .andReturn();
        assertNotNull(held.get());

        mockMvc.perform(get("/api/admin/datasources")
                .header("Authorization", admin.bearer()))
            .andExpect(status().isOk());

        held.get().run();
        mockMvc.perform(asyncDispatch(first)).andExpect(status().isOk());
    }

    @Test
    void connectionPoolExhaustionHoldsPermitAndQueuesSecondRequest() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target, 1, 1, 500);
        CreatedToken token = createToken(dataSourceId);
        Connection held = managedSources.getConnection(dataSourceId);
        try {
            MvcResult first = mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"pool-first","USER_ID":1}]}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            awaitPoolWaiting(dataSourceId, 5_000);

            MvcResult second = mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"pool-second","USER_ID":2}]}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            assertEquals(1, executionPool.queuedTaskCount());

            mockMvc.perform(asyncDispatch(first))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CONNECTION_POOL_TIMEOUT"));
            var poolMetrics = managedSources.poolMetrics().get(dataSourceId);
            assertNotNull(poolMetrics);
            assertTrue(poolMetrics.acquireTimeouts() >= 1);

            held.close();
            held = null;
            mockMvc.perform(asyncDispatch(second)).andExpect(status().isOk());
            assertEquals(1, rowCount(target));
        } finally {
            if (held != null) {
                held.close();
            }
        }
    }

    private void awaitPoolWaiting(long dataSourceId, long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            var pool = managedSources.poolMetrics().get(dataSourceId);
            if (pool != null && pool.threadsAwaitingConnection() > 0) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("data task did not wait for the target connection");
    }

    @Test
    void legacyQueueTimeoutKeepsNumericCodeAndRetryAfter() throws Exception {
        Target target = newTarget();
        long dataSourceId = createDataSource(target, 1);
        String raw = "ak_" + UUID.randomUUID();
        legacyKeys.insert(new com.harrystation.ingest.apikey.ApiKeyRecord(
            null,
            "legacy-queue-" + UUID.randomUUID(),
            dataSourceId,
            com.harrystation.ingest.common.TokenUtil.sha256Hex(raw),
            raw.substring(0, 12),
            "AI_SCORE",
            true,
            null,
            null));
        List<Runnable> workers = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            workers.add(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String originalTimeout = configService.getString(
            ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "30");
        String originalRetry = configService.getString(
            ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, "1");
        long baselineTimeouts = metrics.queueTimeoutCount();
        try {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "1",
                    ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, "2"),
                "test");
            MvcResult first = mockMvc.perform(post("/api/insert")
                    .header("X-API-Key", raw)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"table":"AI_SCORE",
                         "insert_data":{"CODE":"legacy-first","USER_ID":1}}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            assertEquals(1, workers.size());
            MvcResult second = mockMvc.perform(post("/api/insert")
                    .header("X-API-Key", raw)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"table":"AI_SCORE",
                         "insert_data":{"CODE":"legacy-late","USER_ID":2}}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            assertEquals(1, workers.size());

            awaitMetrics(() -> metrics.queueTimeoutCount() > baselineTimeouts, 5_000);
            mockMvc.perform(asyncDispatch(second))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "2"))
                .andExpect(jsonPath("$.code").value(429));

            workers.get(0).run();
            mockMvc.perform(asyncDispatch(first)).andExpect(status().isOk());
            assertEquals(1, rowCount(target));
        } finally {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, originalTimeout,
                    ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, originalRetry),
                "test");
        }
    }

    @Test
    void intakeConcurrencyRejectsWith429AndRetryAfter() throws Exception {
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target));
        String original = configService.getString(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, "20");
        DataIntakeAdmission.Permit held = null;
        try {
            configService.updateValues(
                Map.of(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, "1"),
                "test");
            held = intakeAdmission.acquire();
            mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"intake-busy","USER_ID":1}]}
                        """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("DATA_INTAKE_BUSY"));
        } finally {
            if (held != null) {
                held.close();
            }
            configService.updateValues(
                Map.of(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, original),
                "test");
        }
        assertEquals(0, rowCount(target));
    }

    @Test
    void intakeMemoryBudgetRejectsWith429AndRetryAfter() throws Exception {
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target));
        DataBodyReservation reservation = bodyBudget.beginIntake();
        reservation.addIntake(bodyBudget.intakeLimitBytes());
        try {
            mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"intake-memory","USER_ID":1}]}
                        """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("DATA_INTAKE_MEMORY_LIMIT"));
        } finally {
            reservation.release();
        }
        assertEquals(0, rowCount(target));
    }

    @Test
    void queueMemoryBudgetRejectsWith429AndRetryAfter() throws Exception {
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target));
        DataBodyReservation reservation = bodyBudget.beginIntake();
        reservation.addIntake(bodyBudget.retainedLimitBytes());
        assertTrue(reservation.transferToRetained());
        try {
            mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"queue-memory","USER_ID":1}]}
                        """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("DATA_QUEUE_MEMORY_LIMIT"));
        } finally {
            reservation.release();
        }
        assertEquals(0, rowCount(target));
    }

    @Test
    void queueTimeoutReturns429WithRetryAfterAndNeverRunsCanceledTask() throws Exception {
        Target target = newTarget();
        CreatedToken token = createToken(createDataSource(target, 1));
        List<Runnable> workers = new CopyOnWriteArrayList<>();
        doAnswer(invocation -> {
            workers.add(invocation.getArgument(0));
            return null;
        }).when(executionPool).execute(any(Runnable.class));
        String originalTimeout = configService.getString(
            ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "30");
        String originalRetry = configService.getString(
            ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, "1");
        long baselineTimeouts = metrics.queueTimeoutCount();
        try {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "1",
                    ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, "2"),
                "test");
            MvcResult first = mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"first","USER_ID":1}]}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            assertEquals(1, workers.size());

            MvcResult second = mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token.raw())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"INSERT","table":"AI_SCORE",
                         "rows":[{"CODE":"late","USER_ID":2}]}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            assertEquals(1, workers.size());

            awaitMetrics(() -> metrics.queueTimeoutCount() > baselineTimeouts, 5_000);
            mockMvc.perform(asyncDispatch(second))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "2"))
                .andExpect(jsonPath("$.code").value("DATA_QUEUE_TIMEOUT"));

            workers.get(0).run();
            mockMvc.perform(asyncDispatch(first)).andExpect(status().isOk());
            assertEquals(1, rowCount(target));
        } finally {
            configService.updateValues(
                Map.of(
                    ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, originalTimeout,
                    ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, originalRetry),
                "test");
        }
    }

    private static void awaitMetrics(java.util.function.BooleanSupplier condition, long timeoutMillis)
        throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("condition was not met in time");
            }
            Thread.sleep(10);
        }
    }

    private CreatedToken createToken(long dataSourceId) {
        return createToken(dataSourceId, List.of(DataOperation.INSERT));
    }

    private CreatedToken createToken(long dataSourceId, List<DataOperation> operations) {
        String name = "data-queue-" + UUID.randomUUID();
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            name,
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, "AI_SCORE")),
            operations,
            true,
            null));
        return new CreatedToken(name, created.token(), Long.parseLong(created.tokenInfo().id()));
    }

    private long createDataSource(Target target) {
        return createDataSource(target, 5);
    }

    private long createDataSource(Target target, int maxConcurrency) {
        return createDataSource(target, maxConcurrency, 5, 3000);
    }

    private long createDataSource(
        Target target,
        int maxConcurrency,
        int poolMax,
        int connectionTimeoutMs
    ) {
        var h2 = driverRepository.findByCode("h2").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "data-queue-ds-" + UUID.randomUUID(),
            "h2",
            h2.id(),
            target.url(),
            "sa",
            "",
            WritePolicy.REQUIRE_TRANSACTION,
            poolMax,
            0,
            maxConcurrency,
            connectionTimeoutMs,
            null,
            true,
            0,
            null,
            null));
    }

    private Target newTarget() throws Exception {
        String name = "data_queue_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:" + name + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("""
                CREATE TABLE AI_SCORE (
                    ID BIGINT AUTO_INCREMENT PRIMARY KEY,
                    CODE VARCHAR(32) NOT NULL UNIQUE,
                    USER_ID BIGINT NOT NULL
                )
                """);
        }
        return new Target(url);
    }

    private static void insertRow(Target target, String code, long userId) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             java.sql.PreparedStatement statement = connection.prepareStatement(
                 "INSERT INTO AI_SCORE (CODE, USER_ID) VALUES (?, ?)")) {
            statement.setString(1, code);
            statement.setLong(2, userId);
            statement.executeUpdate();
        }
    }

    private static long userId(Target target, String code) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             java.sql.PreparedStatement statement = connection.prepareStatement(
                 "SELECT USER_ID FROM AI_SCORE WHERE CODE = ?")) {
            statement.setString(1, code);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getLong(1);
            }
        }
    }

    private static int rowCount(Target target) throws Exception {
        try (Connection connection = DriverManager.getConnection(target.url(), "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM AI_SCORE")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private record Target(String url) {
    }

    private record CreatedToken(String name, String raw, long id) {
    }
}
