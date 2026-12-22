package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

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
        doThrow(new RejectedExecutionException("full"))
            .when(executionPool).execute(any(Runnable.class));
        String body = """
            {"operation":"INSERT","table":"AI_SCORE","rows":[{"CODE":"queued","USER_ID":1}]}
            """;

        mockMvc.perform(post("/api/v1/data")
                .header("Authorization", "Bearer " + token.raw())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isTooManyRequests())
            .andExpect(header().string("Retry-After", "1"))
            .andExpect(jsonPath("$.code").value("DATA_QUEUE_FULL"));

        assertTrue(executionPool.retryAfterSeconds() >= 1);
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
