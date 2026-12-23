package com.harrystation.ingest.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

import com.harrystation.ingest.common.ApiException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

@org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="MYSQL_TARGET_TEST", matches="true")
class MySqlLastAdminIT {
    private String ownedSchema;
    private boolean schemaCreated;
    @org.junit.jupiter.api.AfterEach
    void dropOwnedSchema() throws Exception {
        if (!schemaCreated) return;
        try (var connection = java.sql.DriverManager.getConnection(baseUrl(), System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
             var sql = connection.createStatement()) { sql.execute("DROP DATABASE `" + ownedSchema + "`"); }
    }
    private String baseUrl() { return "jdbc:mysql://"+System.getenv("MYSQL_HOST")+":"+System.getenv("MYSQL_PORT")+"/?connectTimeout=5000&socketTimeout=20000"; }

    private record Outcome(boolean success, String errorCode) {
    }

    private record Outcomes(Outcome first, Outcome second) {
    }

    private record Gate(
        CountDownLatch reached,
        CountDownLatch release,
        CountDownLatch bothAtGuard
    ) {
    }

    private record Fixture(
        JdbcTemplate jdbcTemplate,
        UserRepository repository,
        AdminMembershipGuard guard,
        UserService serviceA,
        UserService serviceB,
        long adminA,
        long adminB
    ) {
    }

    @Test
    void twoAdminsConcurrentlyDisablingEachOtherCannotLeaveZeroAdmins() throws Exception {
        Fixture fixture = newFixture("disable");
        Gate gate = gateOnUpdateEnabled(fixture);

        Outcomes outcomes = runConcurrently(
            fixture,
            gate,
            (service, target, actor) -> service.update(target, "ADMIN", false, actor),
            false);

        assertExactlyOneLastAdminFailure(outcomes);
        assertOneEnabledAdmin(fixture.jdbcTemplate());
    }

    @Test
    void twoAdminsConcurrentlyDemotingThemselvesCannotLeaveZeroAdmins() throws Exception {
        Fixture fixture = newFixture("demote");
        Gate gate = gateOnUpdateRole(fixture);

        Outcomes outcomes = runConcurrently(
            fixture,
            gate,
            (service, target, actor) -> service.update(target, "USER", true, target),
            true);

        assertExactlyOneLastAdminFailure(outcomes);
        assertOneEnabledAdmin(fixture.jdbcTemplate());
    }

    private Outcomes runConcurrently(
        Fixture fixture,
        Gate gate,
        Operation operation,
        boolean selfDemotion
    ) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Outcome> first = executor.submit(() -> {
                start.await();
                long actor = selfDemotion ? fixture.adminA() : fixture.adminB();
                return execute(() -> operation.apply(fixture.serviceA(), fixture.adminA(), actor));
            });
            Future<Outcome> second = executor.submit(() -> {
                start.await();
                long actor = selfDemotion ? fixture.adminB() : fixture.adminA();
                return execute(() -> operation.apply(fixture.serviceB(), fixture.adminB(), actor));
            });
            start.countDown();
            assertTrue(gate.bothAtGuard().await(5, TimeUnit.SECONDS),
                "both operations must reach the shared membership guard");
            assertTrue(gate.reached().await(5, TimeUnit.SECONDS));
            gate.release().countDown();
            return new Outcomes(
                first.get(15, TimeUnit.SECONDS),
                second.get(15, TimeUnit.SECONDS));
        } finally {
            gate.release().countDown();
            executor.shutdownNow();
        }
    }

    private static Outcome execute(ThrowingOperation operation) {
        try {
            operation.run();
            return new Outcome(true, null);
        } catch (ApiException ex) {
            return new Outcome(false, ex.getCode());
        } catch (RuntimeException ex) {
            throw ex;
        }
    }

    private static void assertExactlyOneLastAdminFailure(Outcomes outcomes) {
        int successes = (outcomes.first().success() ? 1 : 0) + (outcomes.second().success() ? 1 : 0);
        int lastAdminFailures = ("LAST_ADMIN".equals(outcomes.first().errorCode()) ? 1 : 0)
            + ("LAST_ADMIN".equals(outcomes.second().errorCode()) ? 1 : 0);
        assertEquals(1, successes, "only one concurrent removal may succeed");
        assertEquals(1, lastAdminFailures, "the losing operation must be rejected as LAST_ADMIN");
    }

    private static void assertOneEnabledAdmin(JdbcTemplate jdbcTemplate) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN' AND enabled = TRUE",
            Integer.class);
        assertEquals(1, count);
    }

    private static Gate gateOnUpdateEnabled(Fixture fixture) {
        Gate gate = newGate(fixture);
        AtomicInteger calls = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                gate.reached().countDown();
                awaitGate(gate);
            }
            return invocation.callRealMethod();
        }).when(fixture.repository()).updateEnabled(anyLong(), anyBoolean());
        return gate;
    }

    private static Gate gateOnUpdateRole(Fixture fixture) {
        Gate gate = newGate(fixture);
        AtomicInteger calls = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                gate.reached().countDown();
                awaitGate(gate);
            }
            return invocation.callRealMethod();
        }).when(fixture.repository()).updateRole(anyLong(), anyString());
        return gate;
    }

    private static void awaitGate(Gate gate) {
        try {
            if (!gate.release().await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("gate timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("gate interrupted", ex);
        }
    }

    private static Gate newGate(Fixture fixture) {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch bothAtGuard = new CountDownLatch(1);
        AtomicInteger lockCalls = new AtomicInteger();
        Mockito.doAnswer(invocation -> {
            if (lockCalls.incrementAndGet() == 2) {
                bothAtGuard.countDown();
            }
            return invocation.callRealMethod();
        }).when(fixture.guard()).lock();
        return new Gate(reached, release, bothAtGuard);
    }

    private Fixture newFixture(String prefix) {
        ownedSchema = "gateway_admin_guard_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = java.sql.DriverManager.getConnection(baseUrl(), System.getenv("MYSQL_USER"), System.getenv("MYSQL_PASSWORD"));
             var sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE `" + ownedSchema + "`");
            schemaCreated = true;
        }
        catch (java.sql.SQLException ex) { throw new IllegalStateException("Unable to create isolated guard test schema", ex); }
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        dataSource.setUrl("jdbc:mysql://"+System.getenv("MYSQL_HOST")+":"+System.getenv("MYSQL_PORT")+"/"+ownedSchema+"?connectTimeout=5000&socketTimeout=20000");
        dataSource.setUsername(System.getenv("MYSQL_USER"));
        dataSource.setPassword(System.getenv("MYSQL_PASSWORD"));
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        UserRepository repository = Mockito.spy(new UserRepository(jdbcTemplate));
        RefreshTokenRepository refreshTokenRepository = new RefreshTokenRepository(jdbcTemplate);
        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        AdminMembershipGuard guard = Mockito.spy(new AdminMembershipGuard(jdbcTemplate));
        AuthService authService = Mockito.mock(AuthService.class);
        PasswordEncoder passwordEncoder = Mockito.mock(PasswordEncoder.class);
        com.harrystation.ingest.audit.AdminAuditService auditService =
            Mockito.mock(com.harrystation.ingest.audit.AdminAuditService.class);
        UserService serviceA = new UserService(
            repository,
            passwordEncoder,
            authService,
            refreshTokenRepository,
            new TransactionTemplate(transactionManager),
            guard,
            auditService,
            new com.harrystation.ingest.token.ApiTokenRepository(jdbcTemplate));
        UserService serviceB = new UserService(
            repository,
            passwordEncoder,
            authService,
            refreshTokenRepository,
            new TransactionTemplate(transactionManager),
            guard,
            auditService,
            new com.harrystation.ingest.token.ApiTokenRepository(jdbcTemplate));
        long adminA = repository.insert("last-admin-a-" + UUID.randomUUID(), "hash", "ADMIN", true, false);
        long adminB = repository.insert("last-admin-b-" + UUID.randomUUID(), "hash", "ADMIN", true, false);
        return new Fixture(jdbcTemplate, repository, guard, serviceA, serviceB, adminA, adminB);
    }

    @FunctionalInterface
    private interface Operation {
        void apply(UserService service, long target, long actor);
    }

    @FunctionalInterface
    private interface ThrowingOperation {
        void run();
    }
}
