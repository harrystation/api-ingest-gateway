package com.harrystation.ingest.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.datasource.WritePolicy;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.ApiTokenRequest;
import com.harrystation.ingest.token.ApiTokenSecretResponse;
import com.harrystation.ingest.token.ApiTokenService;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Opt-in only: creates and drops one random schema on the isolated MySQL server. */
@EnabledIfEnvironmentVariable(named = "MYSQL_TARGET_TEST", matches = "true")
@SpringBootTest
@AutoConfigureMockMvc
class MySqlConcurrencyIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private ApiTokenService tokenService;

    @Autowired
    private CryptoService cryptoService;

    @Autowired
    private DataSourceRegistry dataSourceRegistry;

    @Autowired
    private DataWriteTransaction writeTransaction;

    @Autowired
    private DataRuntimeService runtimeService;

    @Autowired
    private SystemConfigService configService;

    @Autowired
    private DataExecutionPool executionPool;

    @Test
    void verifiesMySqlLockWaitCancellationAndTransactionDeadlock() throws Exception {
        String schema = "gateway_concurrency_review_"
            + UUID.randomUUID().toString().replace("-", "");
        String adminUrl = mySqlUrl(null);
        try (Connection admin = DriverManager.getConnection(
            adminUrl,
            System.getenv("MYSQL_USER"),
            System.getenv("MYSQL_PASSWORD"))) {
            try (Statement statement = admin.createStatement()) {
                statement.execute("CREATE DATABASE `" + schema + "`");
            }
            try {
                String targetUrl = mySqlUrl(schema);
                try (Connection target = DriverManager.getConnection(
                    targetUrl,
                    System.getenv("MYSQL_USER"),
                    System.getenv("MYSQL_PASSWORD"));
                     Statement statement = target.createStatement()) {
                    statement.execute("""
                        CREATE TABLE LOCK_ITEMS (
                            ID BIGINT PRIMARY KEY,
                            CODE VARCHAR(64) NOT NULL UNIQUE,
                            NAME VARCHAR(64)
                        ) ENGINE=InnoDB
                        """);
                    statement.execute("INSERT INTO LOCK_ITEMS VALUES (1, 'A', 'alpha')");
                    statement.execute("""
                        CREATE TABLE DEADLOCK_ITEMS (
                            ID INT PRIMARY KEY,
                            NAME VARCHAR(64)
                        ) ENGINE=InnoDB
                        """);
                    statement.execute("INSERT INTO DEADLOCK_ITEMS VALUES (1, 'one'), (2, 'two')");
                }
                long dataSourceId = createDataSource(targetUrl);
                String token = createToken(dataSourceId, "LOCK_ITEMS");
                String originalBudget = configService.getString(
                    ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "15");
                try {
                    runtimeService.update(
                        Map.of(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "1"),
                        "test");
                    verifyLockWaitCancellation(targetUrl, token, dataSourceId);
                } finally {
                    runtimeService.update(
                        Map.of(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, originalBudget),
                        "test");
                }
                verifyDeadlock();
            } finally {
                try (Statement statement = admin.createStatement()) {
                    statement.execute("DROP DATABASE `" + schema + "`");
                }
            }
        }
    }

    private void verifyLockWaitCancellation(
        String targetUrl,
        String token,
        long dataSourceId
    ) throws Exception {
        try (Connection blocker = DriverManager.getConnection(
            targetUrl,
            System.getenv("MYSQL_USER"),
            System.getenv("MYSQL_PASSWORD"))) {
            blocker.setAutoCommit(false);
            try (PreparedStatement statement = blocker.prepareStatement(
                "UPDATE LOCK_ITEMS SET NAME = 'blocked' WHERE CODE = 'A'")) {
                assertEquals(1, statement.executeUpdate());
            }
            MvcResult result = mockMvc.perform(post("/api/v1/data")
                    .header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"operation":"UPDATE","table":"LOCK_ITEMS",
                         "values":{"NAME":"gateway-update"},
                         "where":[{"column":"CODE","op":"eq","value":"A"}]}
                        """))
                .andExpect(request().asyncStarted())
                .andReturn();
            mockMvc.perform(asyncDispatch(result))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("TARGET_TIMEOUT"));
            awaitExecutionIdle();
            blocker.rollback();
        }
        assertEquals("alpha", singleString(
            targetUrl,
            "SELECT NAME FROM LOCK_ITEMS WHERE CODE = ?",
            "A"));
        assertEquals(0, executionPool.activeCount());
    }

    private void verifyDeadlock() throws Exception {
        DataSourceRecord source = dataSourceRepository.findAll().stream()
            .filter(record -> record.name().startsWith("mysql-concurrency-"))
            .findFirst()
            .orElseThrow();
        Connection first = dataSourceRegistry.getConnection(source.id());
        Connection second = dataSourceRegistry.getConnection(source.id());
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DataWriteTransaction.WriteOutcome<Boolean>> firstFuture = executor.submit(
                () -> writeTransaction.execute(first, source, 1, connection -> {
                    updateRow(connection, 1, "tx1-row1");
                    barrier.await(5, TimeUnit.SECONDS);
                    updateRow(connection, 2, "tx1-row2");
                    return true;
                }));
            Future<DataWriteTransaction.WriteOutcome<Boolean>> secondFuture = executor.submit(
                () -> writeTransaction.execute(second, source, 1, connection -> {
                    updateRow(connection, 2, "tx2-row2");
                    barrier.await(5, TimeUnit.SECONDS);
                    updateRow(connection, 1, "tx2-row1");
                    return true;
                }));
            int deadlocks = 0;
            int successes = 0;
            for (Future<DataWriteTransaction.WriteOutcome<Boolean>> future : List.of(firstFuture, secondFuture)) {
                try {
                    future.get(15, TimeUnit.SECONDS);
                    successes++;
                } catch (ExecutionException ex) {
                    if (ex.getCause() instanceof ApiException api
                        && "TARGET_DEADLOCK".equals(api.getCode())) {
                        deadlocks++;
                    } else {
                        throw ex;
                    }
                }
            }
            assertEquals(1, deadlocks);
            assertEquals(1, successes);
        } finally {
            executor.shutdownNow();
            first.close();
            second.close();
        }
    }

    private static void updateRow(Connection connection, int id, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "UPDATE DEADLOCK_ITEMS SET NAME = ? WHERE ID = ?")) {
            statement.setString(1, name);
            statement.setInt(2, id);
            statement.executeUpdate();
        }
    }

    private void awaitExecutionIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (executionPool.activeCount() > 0) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("gateway execution did not stop after lock-wait cancellation");
            }
            Thread.sleep(10);
        }
    }

    private long createDataSource(String url) {
        var mysql = driverRepository.findByCode("mysql").orElseThrow();
        return dataSourceRepository.insert(new DataSourceRecord(
            null,
            "mysql-concurrency-" + UUID.randomUUID(),
            "mysql",
            mysql.id(),
            url,
            System.getenv("MYSQL_USER"),
            cryptoService.encrypt(System.getenv("MYSQL_PASSWORD")),
            WritePolicy.REQUIRE_TRANSACTION,
            2,
            0,
            2,
            5000,
            "UTC",
            true,
            0,
            null,
            null));
    }

    private String createToken(long dataSourceId, String allowedTable) {
        ApiTokenSecretResponse created = tokenService.create(new ApiTokenRequest(
            "mysql-concurrency-" + UUID.randomUUID(),
            dataSourceId,
            "json",
            List.of(new TableIdentity(null, null, allowedTable)),
            List.of(DataOperation.UPDATE),
            true,
            null));
        return created.token();
    }

    private static String mySqlUrl(String schema) {
        return "jdbc:mysql://" + System.getenv("MYSQL_HOST") + ":" + System.getenv("MYSQL_PORT")
            + "/" + (schema == null ? "" : schema)
            + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
    }

    private static String singleString(String url, String sql, String parameter) throws Exception {
        try (Connection connection = DriverManager.getConnection(
            url, System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, parameter);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getString(1);
            }
        }
    }
}
