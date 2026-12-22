package com.harrystation.ingest.datasource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.driver.JdbcDriverService;
import com.harrystation.ingest.driver.UpdateDriverRequest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Deterministic lifecycle interleavings that cannot be covered by simple
 * sequential API calls. The package-visible connection overload represents a
 * data request that read its row before the lifecycle lock and resumes after
 * an administrator update/disable.
 */
@SpringBootTest
class DataSourceLifecycleRaceTests {

    @Autowired
    private DataSourceService dataSourceService;

    @Autowired
    private DataSourceRegistry registry;

    @Autowired
    private DataSourceRepository repository;

    @Autowired
    private JdbcDriverRepository driverRepository;

    @Autowired
    private JdbcDriverService driverService;

    @Test
    void temporaryTestRespectsDriverWriteLock() throws Exception {
        long id = createDataSource(createTarget("TEST_DRIVER_LOCK"));
        DataSourceRecord record = repository.findById(id).orElseThrow();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var result = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<ConnectionTestResult>>();
        try {
            registry.withDriverWriteLock(record.driverId(), () -> {
                result.set(executor.submit(() -> {
                    entered.countDown();
                    return registry.testConnection(record);
                }));
                try {
                    assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                    assertThrows(java.util.concurrent.TimeoutException.class,
                        () -> result.get().get(500, java.util.concurrent.TimeUnit.MILLISECONDS));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(ex);
                }
            });
            assertEquals("H2", result.get().get(10, java.util.concurrent.TimeUnit.SECONDS).productName());
        } finally {
            executor.shutdownNow();
            dataSourceService.delete(id);
        }
    }
    @Test
    void staleSnapshotAfterUpdateCannotRepublishOldPool() throws Exception {
        String oldUrl = createTarget("ONLY_OLD");
        String newUrl = createTarget("ONLY_NEW");
        long id = createDataSource(oldUrl);
        try {
            try (Connection ignored = registry.getConnection(id)) {
                // Materialize the old current pool before the admin update.
            }
            DataSourceRecord stale = repository.findById(id).orElseThrow();
            DataSourceResponse updated = dataSourceService.update(id, updateRequest(0L, newUrl, null));
            assertEquals(1L, updated.version());

            try (Connection connection = registry.getConnection(id, stale)) {
                assertTable(connection, "ONLY_NEW");
            }
            assertEquals(1L, registry.currentVersion(id));
        } finally {
            dataSourceService.delete(id);
        }
    }

    @Test
    void staleSnapshotAfterDisableCannotRecreatePool() throws Exception {
        String oldUrl = createTarget("ONLY_DISABLE");
        long id = createDataSource(oldUrl);
        try {
            try (Connection ignored = registry.getConnection(id)) {
                // Materialize the old current pool before the admin disable.
            }
            DataSourceRecord stale = repository.findById(id).orElseThrow();
            DataSourceResponse disabled = dataSourceService.update(
                id,
                updateRequest(0L, null, false));
            assertEquals(1L, disabled.version());
            assertFalse(disabled.enabled());

            ApiException error = assertThrows(
                ApiException.class,
                () -> registry.getConnection(id, stale));
            assertEquals("DATASOURCE_DISABLED", error.getCode());
            assertFalse(registry.hasPool(id));
            assertEquals(1L, registry.currentVersion(id));
        } finally {
            dataSourceService.delete(id);
        }
    }

    @Test
    void olderCandidatePublicationCannotOverwriteNewerVersion() throws Exception {
        String oldUrl = createTarget("ONLY_V0");
        String middleUrl = createTarget("ONLY_V1");
        String finalUrl = createTarget("ONLY_V2");
        long id = createDataSource(oldUrl);
        try {
            DataSourceResponse first = dataSourceService.update(id, updateRequest(0L, middleUrl, null));
            assertEquals(1L, first.version());
            DataSourceRecord versionOne = repository.findById(id).orElseThrow();
            DataSourceRegistry.PreparedPool lateVersionOne = registry.preparePool(versionOne);

            DataSourceResponse second = dataSourceService.update(id, updateRequest(1L, finalUrl, null));
            assertEquals(2L, second.version());

            // Simulate update #1 finishing its pool publication after update #2.
            registry.activate(id, lateVersionOne, 1L);
            assertEquals(2L, registry.currentVersion(id));
            try (Connection connection = registry.getConnection(id)) {
                assertTable(connection, "ONLY_V2");
            }
        } finally {
            dataSourceService.delete(id);
        }
    }

    @Test
    void staleSnapshotAfterDriverDisableCannotRebuildPool() throws Exception {
        long driverId = h2DriverId();
        String oldUrl = createTarget("ONLY_DRIVER_DISABLE");
        long id = createDataSource(oldUrl);
        try {
            try (Connection ignored = registry.getConnection(id)) {
                // Materialize a pool that uses the driver.
            }
            DataSourceRecord stale = repository.findById(id).orElseThrow();
            try {
                driverService.update(driverId, new UpdateDriverRequest(null, false));
                ApiException error = assertThrows(
                    ApiException.class,
                    () -> registry.getConnection(id, stale));
                assertEquals("DRIVER_DISABLED", error.getCode());
                assertFalse(registry.hasPool(id));
            } finally {
                driverService.update(driverId, new UpdateDriverRequest(null, true));
            }
        } finally {
            dataSourceService.delete(id);
        }
    }

    private long createDataSource(String jdbcUrl) {
        long driverId = h2DriverId();
        DataSourceResponse created = dataSourceService.create(new DataSourceRequest(
            "lifecycle-race-" + UUID.randomUUID(),
            driverId,
            jdbcUrl,
            "sa",
            "",
            null,
            null,
            null,
            5,
            0,
            5,
            3000,
            null,
            true));
        return Long.parseLong(created.id());
    }

    private long h2DriverId() {
        return driverRepository.findByCode("h2")
            .orElseThrow(() -> new IllegalStateException("H2 builtin driver is missing"))
            .id();
    }

    private DataSourceRequest updateRequest(Long version, String jdbcUrl, Boolean enabled) {
        return new DataSourceRequest(
            null,
            null,
            jdbcUrl,
            null,
            null,
            null,
            version,
            null,
            null,
            null,
            null,
            null,
            null,
            enabled);
    }

    private String createTarget(String table) throws Exception {
        String url = "jdbc:h2:mem:lifecycle_" + UUID.randomUUID().toString().replace("-", "")
            + ";DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE " + table + " (ID INT)");
            statement.execute("INSERT INTO " + table + " VALUES (1)");
        }
        return url;
    }

    private void assertTable(Connection connection, String table) throws Exception {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(resultSet.next());
            assertEquals(1, resultSet.getInt(1));
        }
    }
}
