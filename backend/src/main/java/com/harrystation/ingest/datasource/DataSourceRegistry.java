package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.driver.DriverInstanceDataSource;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DataSourceRegistry {

    private final DataSourceRepository repository;
    private final CryptoService cryptoService;
    private final JdbcDriverRegistry driverRegistry;
    private final Object lifecycleLock = new Object();
    private final Map<Long, ManagedPool> currentPools = new ConcurrentHashMap<>();
    private final Set<ManagedPool> retiringPools = ConcurrentHashMap.newKeySet();
    private final ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ingest-pool-lifecycle");
        thread.setDaemon(true);
        return thread;
    });

    public DataSourceRegistry(
        DataSourceRepository repository,
        CryptoService cryptoService,
        JdbcDriverRegistry driverRegistry
    ) {
        this.repository = repository;
        this.cryptoService = cryptoService;
        this.driverRegistry = driverRegistry;
    }

    public Connection getConnection(long id) throws SQLException {
        DataSourceRecord record = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        if (!record.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "DATASOURCE_DISABLED", "数据源已停用");
        }
        ManagedPool leasePool;
        synchronized (lifecycleLock) {
            ManagedPool existing = currentPools.get(id);
            if (existing != null && existing.version == record.version()) {
                leasePool = existing;
            } else {
                HikariDataSource candidate;
                try {
                    candidate = createPool(record);
                } catch (RuntimeException ex) {
                    // Keep the old pool current when the replacement cannot be created.
                    throw ex;
                }
                if (existing != null) {
                    retireLocked(existing);
                }
                ManagedPool fresh = new ManagedPool(candidate, driverIdOf(record), record.version());
                currentPools.put(id, fresh);
                leasePool = fresh;
            }
            leasePool.leases.incrementAndGet();
        }

        Connection connection;
        try {
            connection = leasePool.pool.getConnection();
        } catch (SQLException | RuntimeException ex) {
            releaseLease(leasePool);
            throw ex;
        }
        return leasedConnection(connection, leasePool);
    }

    public PreparedPool preparePool(DataSourceRecord record) {
        HikariDataSource candidate = createPool(record, "ingest-ds-" + record.id() + "-candidate-" + UUID.randomUUID());
        return new PreparedPool(candidate, driverIdOf(record));
    }

    public void activate(long id, PreparedPool prepared, long version) {
        synchronized (lifecycleLock) {
            ManagedPool old = currentPools.remove(id);
            if (old != null) {
                retireLocked(old);
            }
            currentPools.put(id, new ManagedPool(prepared.pool, prepared.driverId, version));
        }
    }

    public void discard(PreparedPool prepared) {
        if (prepared != null) {
            prepared.pool.close();
        }
    }

    public void retire(long id) {
        synchronized (lifecycleLock) {
            ManagedPool old = currentPools.remove(id);
            if (old != null) {
                retireLocked(old);
            }
        }
    }

    public void retireByDriver(long driverId) {
        synchronized (lifecycleLock) {
            currentPools.entrySet().removeIf(entry -> {
                if (entry.getValue().driverId != driverId) {
                    return false;
                }
                retireLocked(entry.getValue());
                return true;
            });
        }
        evictDriverWhenIdle(driverId);
    }

    public boolean hasPoolsForDriver(long driverId) {
        synchronized (lifecycleLock) {
            if (currentPools.values().stream().anyMatch(pool -> pool.driverId == driverId)) {
                return true;
            }
            return retiringPools.stream().anyMatch(pool -> pool.driverId == driverId);
        }
    }

    /**
     * Used by driver deletion. Idle pools close asynchronously, so wait briefly
     * for that bookkeeping; active leases are never force-closed.
     */
    public boolean awaitPoolsDrained(long driverId, long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (true) {
            List<CompletableFuture<Void>> pending = new ArrayList<>();
            boolean hasCurrent = false;
            synchronized (lifecycleLock) {
                hasCurrent = currentPools.values().stream().anyMatch(pool -> pool.driverId == driverId);
                for (ManagedPool pool : retiringPools) {
                    if (pool.driverId == driverId) {
                        pending.add(pool.drained);
                    }
                }
            }
            if (hasCurrent) {
                retireByDriver(driverId);
                continue;
            }
            if (pending.isEmpty()) {
                return true;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            try {
                CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]))
                    .get(remaining, TimeUnit.NANOSECONDS);
            } catch (TimeoutException ex) {
                return false;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            } catch (ExecutionException ex) {
                return false;
            }
        }
    }

    public boolean hasPool(long id) {
        return currentPools.containsKey(id);
    }

    public int retiredPoolCount() {
        return retiringPools.size();
    }

    public ConnectionTestResult testConnection(DataSourceRecord record) {
        HikariConfig config = new HikariConfig();
        config.setDataSource(buildDriverDataSource(record));
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(record.connectionTimeoutMs());
        config.setValidationTimeout(validationTimeout(record.connectionTimeoutMs()));
        config.setInitializationFailTimeout(-1);
        config.setPoolName("ingest-test-" + UUID.randomUUID());
        HikariDataSource pool = null;
        try {
            pool = new HikariDataSource(config);
            try (Connection connection = pool.getConnection()) {
                DatabaseMetaData metaData = connection.getMetaData();
                return new ConnectionTestResult(
                    metaData.getDatabaseProductName(),
                    metaData.getDatabaseProductVersion());
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            throw JdbcErrors.connectionFailed(ex);
        } finally {
            if (pool != null) {
                pool.close();
            }
        }
    }

    @PreDestroy
    public void closeAll() {
        List<ManagedPool> toClose = new ArrayList<>();
        synchronized (lifecycleLock) {
            toClose.addAll(currentPools.values());
            currentPools.clear();
            toClose.addAll(retiringPools);
            retiringPools.clear();
        }
        for (ManagedPool pool : toClose) {
            pool.pool.close();
        }
        lifecycleExecutor.shutdownNow();
    }

    private HikariDataSource createPool(DataSourceRecord record) {
        return createPool(record, "ingest-ds-" + record.id());
    }

    private HikariDataSource createPool(DataSourceRecord record, String poolName) {
        HikariConfig config = new HikariConfig();
        config.setDataSource(buildDriverDataSource(record));
        config.setMaximumPoolSize(record.poolMax());
        config.setMinimumIdle(record.poolMin());
        config.setConnectionTimeout(record.connectionTimeoutMs());
        config.setValidationTimeout(validationTimeout(record.connectionTimeoutMs()));
        config.setInitializationFailTimeout(-1);
        config.setPoolName(poolName);
        return new HikariDataSource(config);
    }

    private DriverInstanceDataSource buildDriverDataSource(DataSourceRecord record) {
        if (record.driverId() == null) {
            throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "DRIVER_NOT_CONFIGURED",
                "数据源未绑定 JDBC 驱动");
        }
        Driver driver = driverRegistry.getDriver(record.driverId());
        String password = cryptoService.decrypt(record.passwordCipher());
        return new DriverInstanceDataSource(driver, record.jdbcUrl(), record.username(), password);
    }

    private void retireLocked(ManagedPool pool) {
        if (!pool.retiring) {
            pool.retiring = true;
            retiringPools.add(pool);
        }
        scheduleCloseIfIdleLocked(pool);
    }

    private void scheduleCloseIfIdleLocked(ManagedPool pool) {
        if (pool.retiring && pool.leases.get() == 0 && pool.closing.compareAndSet(false, true)) {
            lifecycleExecutor.execute(() -> {
                try {
                    pool.pool.close();
                } finally {
                    retiringPools.remove(pool);
                    pool.drained.complete(null);
                }
            });
        }
    }

    private void releaseLease(ManagedPool pool) {
        synchronized (lifecycleLock) {
            int remaining = pool.leases.decrementAndGet();
            if (remaining == 0) {
                scheduleCloseIfIdleLocked(pool);
            }
        }
    }

    private Connection leasedConnection(Connection delegate, ManagedPool pool) {
        AtomicBoolean closed = new AtomicBoolean(false);
        return (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, args) -> {
                String name = method.getName();
                if ("close".equals(name)) {
                    if (closed.compareAndSet(false, true)) {
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        } finally {
                            releaseLease(pool);
                        }
                    }
                    return null;
                }
                if ("abort".equals(name)) {
                    if (closed.compareAndSet(false, true)) {
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        } finally {
                            releaseLease(pool);
                        }
                    }
                    return null;
                }
                try {
                    return method.invoke(delegate, args);
                } catch (InvocationTargetException ex) {
                    throw ex.getTargetException();
                }
            });
    }

    private void evictDriverWhenIdle(long driverId) {
        List<CompletableFuture<Void>> pending = new ArrayList<>();
        boolean hasCurrent = false;
        synchronized (lifecycleLock) {
            hasCurrent = currentPools.values().stream().anyMatch(pool -> pool.driverId == driverId);
            for (ManagedPool pool : retiringPools) {
                if (pool.driverId == driverId) {
                    pending.add(pool.drained);
                }
            }
        }
        if (hasCurrent) {
            return;
        }
        if (pending.isEmpty()) {
            driverRegistry.evictIfDisabled(driverId);
            return;
        }
        CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]))
            .whenComplete((unused, error) -> evictDriverWhenIdle(driverId));
    }

    private static long driverIdOf(DataSourceRecord record) {
        return record.driverId() == null ? -1L : record.driverId();
    }

    private static long validationTimeout(int connectionTimeoutMs) {
        return Math.max(250, Math.min(3000, connectionTimeoutMs - 500L));
    }

    public static final class PreparedPool {
        private final HikariDataSource pool;
        private final long driverId;

        private PreparedPool(HikariDataSource pool, long driverId) {
            this.pool = pool;
            this.driverId = driverId;
        }
    }

    private static final class ManagedPool {
        private final HikariDataSource pool;
        private final long driverId;
        private final long version;
        private final AtomicInteger leases = new AtomicInteger();
        private final AtomicBoolean closing = new AtomicBoolean(false);
        private final CompletableFuture<Void> drained = new CompletableFuture<>();
        private boolean retiring;

        private ManagedPool(HikariDataSource pool, long driverId, long version) {
            this.pool = pool;
            this.driverId = driverId;
            this.version = version;
        }
    }
}
