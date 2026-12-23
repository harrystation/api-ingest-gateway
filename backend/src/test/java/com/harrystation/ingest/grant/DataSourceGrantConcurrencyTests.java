package com.harrystation.ingest.grant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRequest;
import com.harrystation.ingest.datasource.DataSourceResponse;
import com.harrystation.ingest.datasource.DataSourceService;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest
class DataSourceGrantConcurrencyTests {

    @Autowired
    private DataSourceGrantService grantService;

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private UserService userService;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private GrantTableValidator tableValidator;

    @BeforeEach
    void resetValidator() {
        reset(tableValidator);
    }

    @AfterEach
    void clearValidator() {
        reset(tableValidator);
    }

    @Test
    void twoControlledCreatesLeaveOnlyOneCurrentGrant() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch bothAtMetadata = new CountDownLatch(2);
        doAnswer(invocation -> {
            bothAtMetadata.countDown();
            assertTrue(bothAtMetadata.await(5, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(tableValidator).resolveAndNormalize(any(), anyList());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DataSourceGrantResponse> first = executor.submit(() -> create(fixture));
            Future<DataSourceGrantResponse> second = executor.submit(() -> create(fixture));
            Outcome outcome = outcomes(first, second);
            assertEquals(1, outcome.successes());
            assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant WHERE user_id = ? AND data_source_id = ?",
                fixture.user.id(), fixture.dataSourceId));
            assertEquals(1, count("SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
                fixture.user.id(), fixture.dataSourceId));
            assertEquals(1, outcome.conflicts("ALREADY_EXISTS"));
            assertEquals(0, outcome.otherErrors());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void twoControlledEditsWithSameVersionOnlyOneWins() throws Exception {
        Fixture fixture = fixture();
        DataSourceGrantResponse grant = create(fixture);
        CountDownLatch bothAtMetadata = new CountDownLatch(2);
        doAnswer(invocation -> {
            bothAtMetadata.countDown();
            assertTrue(bothAtMetadata.await(5, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(tableValidator).resolveAndNormalize(any(), anyList());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<DataSourceGrantResponse> first = executor.submit(() -> grantService.update(
                Long.parseLong(grant.id()),
                new DataSourceGrantUpdateRequest(
                    List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                    List.of(DataOperation.SELECT),
                    false,
                    0L)));
            Future<DataSourceGrantResponse> second = executor.submit(() -> grantService.update(
                Long.parseLong(grant.id()),
                new DataSourceGrantUpdateRequest(
                    List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                    List.of(DataOperation.SELECT),
                    false,
                    0L)));
            Outcome outcome = outcomes(first, second);
            assertEquals(1, outcome.successes());
            assertEquals(1, outcome.conflicts("VERSION_CONFLICT"));
            assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT version FROM data_source_grant WHERE id = ?", Long.class, Long.parseLong(grant.id())));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void editRacingWithRevokeLeavesNoPointerToRevokedGrant() throws Exception {
        Fixture fixture = fixture();
        DataSourceGrantResponse grant = create(fixture);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(tableValidator).resolveAndNormalize(any(), anyList());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<DataSourceGrantResponse> update = executor.submit(() -> grantService.update(
                Long.parseLong(grant.id()),
                new DataSourceGrantUpdateRequest(
                    List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                    List.of(DataOperation.SELECT),
                    false,
                    0L)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            DataSourceGrantResponse revoked = grantService.revoke(
                Long.parseLong(grant.id()), new DataSourceGrantRevokeRequest(0L));
            assertTrue(revoked.revoked());
            release.countDown();
            ApiException error = assertThrows(
                ApiException.class,
                () -> {
                    try {
                        update.get(10, TimeUnit.SECONDS);
                    } catch (java.util.concurrent.ExecutionException ex) {
                        if (ex.getCause() instanceof RuntimeException runtime) {
                            throw runtime;
                        }
                        throw new RuntimeException(ex.getCause());
                    }
                });
            assertEquals("GRANT_REVOKED", error.getCode());
            assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant_current WHERE grant_id = ?",
                Long.parseLong(grant.id())));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void omittedUpdateCannotMergeStaleOriginalAfterConcurrentEdit() throws Exception {
        Fixture fixture = fixture(true);
        DataSourceGrantResponse grant = grantService.create(
            fixture.user.id(),
            new DataSourceGrantCreateRequest(
                fixture.dataSourceId,
                List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                List.of(DataOperation.SELECT),
                true));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger validatorCalls = new AtomicInteger();
        doAnswer(invocation -> {
            if (validatorCalls.incrementAndGet() == 1) {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
            }
            return invocation.callRealMethod();
        }).when(tableValidator).resolveAndNormalize(any(), anyList());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<DataSourceGrantResponse> staleOmittedUpdate = executor.submit(() -> grantService.update(
                Long.parseLong(grant.id()),
                new DataSourceGrantUpdateRequest(
                    List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                    null,
                    null,
                    0L)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            DataSourceGrantResponse winner = grantService.update(
                Long.parseLong(grant.id()),
                new DataSourceGrantUpdateRequest(
                    List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                    List.of(DataOperation.SELECT),
                    false,
                    0L));
            assertEquals(1L, winner.version());
            release.countDown();
            ApiException error = assertThrows(
                ApiException.class,
                () -> {
                    try {
                        staleOmittedUpdate.get(10, TimeUnit.SECONDS);
                    } catch (java.util.concurrent.ExecutionException ex) {
                        if (ex.getCause() instanceof RuntimeException runtime) {
                            throw runtime;
                        }
                        throw new RuntimeException(ex.getCause());
                    }
                });
            assertEquals("VERSION_CONFLICT", error.getCode());
            assertEquals(1L, jdbcTemplate.queryForObject(
                "SELECT version FROM data_source_grant WHERE id = ?", Long.class, Long.parseLong(grant.id())));
            assertEquals(false, jdbcTemplate.queryForObject(
                "SELECT allow_table_info FROM data_source_grant WHERE id = ?",
                Boolean.class, Long.parseLong(grant.id())));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void metadataValidationIsOutsideRowLocksAndStaleSnapshotIsRejected() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(tableValidator).resolveAndNormalize(any(), anyList());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<DataSourceGrantResponse> create = executor.submit(() -> create(fixture));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            DataSourceResponse updated = dataSourceService.update(
                fixture.dataSourceId,
                new DataSourceRequest(
                    "renamed-" + suffix(), null, null, null, null, null, 0L,
                    null, null, null, null, null, null, null));
            assertEquals(1L, updated.version());
            release.countDown();
            ApiException error = assertThrows(
                ApiException.class,
                () -> {
                    try {
                        create.get(10, TimeUnit.SECONDS);
                    } catch (java.util.concurrent.ExecutionException ex) {
                        if (ex.getCause() instanceof RuntimeException runtime) {
                            throw runtime;
                        }
                        throw new RuntimeException(ex.getCause());
                    }
                });
            assertEquals("VERSION_CONFLICT", error.getCode());
            assertEquals(0, count("SELECT COUNT(*) FROM data_source_grant WHERE user_id = ? AND data_source_id = ?",
                fixture.user.id(), fixture.dataSourceId));
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    private DataSourceGrantResponse create(Fixture fixture) {
        return grantService.create(
            fixture.user.id(),
            new DataSourceGrantCreateRequest(
                fixture.dataSourceId,
                List.of(new TableIdentity(null, "GRANT_A", "ITEM")),
                List.of(DataOperation.SELECT),
                false));
    }

    private Fixture fixture() throws Exception {
        return fixture(false);
    }

    private Fixture fixture(boolean allowTableInfo) throws Exception {
        String suffix = suffix();
        String url = "jdbc:h2:mem:grant_conc_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS GRANT_A");
            statement.execute("CREATE TABLE GRANT_A.ITEM (ID BIGINT PRIMARY KEY, NAME VARCHAR(100))");
        }
        DataSourceResponse dataSource = dataSourceService.create(new DataSourceRequest(
            "grant-conc-ds-" + suffix,
            driverRepository.findByCode("h2").orElseThrow().id(),
            url,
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
            List.of(DataOperation.SELECT),
            allowTableInfo));
        UserRecord user = userService.create(
            "grant-conc-user-" + suffix, "Password123!", "USER", true);
        return new Fixture(Long.parseLong(dataSource.id()), user);
    }

    private Outcome outcomes(
        Future<DataSourceGrantResponse> first,
        Future<DataSourceGrantResponse> second
    ) throws Exception {
        int successes = 0;
        int conflicts = 0;
        int otherErrors = 0;
        String conflictCode = null;
        for (Future<DataSourceGrantResponse> future : List.of(first, second)) {
            try {
                future.get(10, TimeUnit.SECONDS);
                successes++;
            } catch (java.util.concurrent.ExecutionException ex) {
                if (ex.getCause() instanceof ApiException api) {
                    if (api.getStatus().value() == 409) {
                        conflicts++;
                        conflictCode = api.getCode();
                    } else {
                        otherErrors++;
                    }
                } else {
                    otherErrors++;
                }
            }
        }
        return new Outcome(successes, conflicts, otherErrors, conflictCode);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private record Fixture(long dataSourceId, UserRecord user) {
    }

    private record Outcome(
        int successes,
        int conflicts,
        int otherErrors,
        String conflictCode
    ) {
        int conflicts(String code) {
            return code.equals(conflictCode) ? conflicts : 0;
        }
    }

    private static String suffix() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }
}
