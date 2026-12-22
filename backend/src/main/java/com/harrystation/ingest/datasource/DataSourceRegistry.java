package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.driver.DriverInstanceDataSource;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import jakarta.annotation.PreDestroy;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DataSourceRegistry {

    private final DataSourceRepository repository;
    private final CryptoService cryptoService;
    private final JdbcDriverRegistry driverRegistry;
    private final Map<Long, SourceState> sources = new ConcurrentHashMap<>();
    private final Set<ManagedPool> retiringPools = ConcurrentHashMap.newKeySet();
    private final Map<Long, ReentrantReadWriteLock> driverLocks = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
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
        DataSourceRecord snapshot = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        return getConnection(id, snapshot);
    }

    /**
     * Package-visible entry point that retains the record snapshot read before
     * the lifecycle lock. The snapshot is never trusted for publication: the
     * current row, lifecycle version and driver availability are rechecked
     * under the per-source lock.
     */
    Connection getConnection(long id, DataSourceRecord snapshot) throws SQLException {
        SourceState state = sourceState(id);
        ManagedPool leasePool;
        state.lock.lock();
        try {
            DataSourceRecord fresh = repository.findById(id).orElse(null);
            if (fresh == null) {
                retireCurrentLocked(state);
                state.deleted = true;
                if (snapshot != null) {
                    state.latestVersion = Math.max(state.latestVersion, snapshot.version());
                }
                throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在");
            }
            if (state.latestVersion > fresh.version()) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "VERSION_CONFLICT",
                    "数据源版本状态已变化，请重试");
            }
            if (!fresh.enabled()) {
                retireCurrentLocked(state);
                state.latestVersion = fresh.version();
                throw new ApiException(HttpStatus.FORBIDDEN, "DATASOURCE_DISABLED", "数据源已停用");
            }

            List<Lock> driverReadLocks = acquireDriverReadLocks(driverIds(fresh));
            try {
                if (fresh.driverId() != null) {
                    try {
                        driverRegistry.getDriver(fresh.driverId());
                    } catch (ApiException ex) {
                        retireCurrentLocked(state);
                        state.latestVersion = fresh.version();
                        throw ex;
                    }
                }
                ManagedPool existing = state.current;
                if (existing != null && existing.version == fresh.version()) {
                    leasePool = existing;
                } else {
                    HikariDataSource candidate = createPool(fresh);
                    if (existing != null) {
                        retirePool(existing);
                    }
                    ManagedPool freshPool = new ManagedPool(candidate, driverIdOf(fresh), fresh.version());
                    state.current = freshPool;
                    leasePool = freshPool;
                }
                leasePool.leases.incrementAndGet();
                state.latestVersion = fresh.version();
                state.deleted = false;
            } finally {
                releaseDriverLocks(driverReadLocks);
            }
        } finally {
            state.lock.unlock();
        }

        Connection connection;
        try {
            connection = leasePool.pool.getConnection();
        } catch (SQLException | RuntimeException ex) {
            if (isPoolAcquireTimeout(ex)) {
                leasePool.acquireTimeouts.incrementAndGet();
            }
            releaseLease(leasePool);
            throw ex;
        }
        return leasedConnection(connection, leasePool);
    }

    public <T> T withSourceLock(long id, Supplier<T> action) {
        SourceState state = sourceState(id);
        state.lock.lock();
        try {
            return action.get();
        } finally {
            state.lock.unlock();
        }
    }

    public <T> T withDriverReadLocks(Collection<Long> ids, Supplier<T> action) {
        List<Lock> locks = acquireDriverReadLocks(ids);
        try {
            return action.get();
        } finally {
            releaseDriverLocks(locks);
        }
    }

    public void withDriverWriteLock(long driverId, Runnable action) {
        Lock lock = driverLock(driverId).writeLock();
        lock.lock();
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    public PreparedPool preparePool(DataSourceRecord record) {
        HikariDataSource candidate = createPool(
            record,
            "ingest-ds-" + record.id() + "-candidate-" + UUID.randomUUID());
        return new PreparedPool(candidate, driverIdOf(record));
    }

    public void activate(long id, PreparedPool prepared, long version) {
        if (prepared == null) {
            return;
        }
        SourceState state = sourceState(id);
        state.lock.lock();
        try {
            if (state.deleted || version <= state.latestVersion) {
                discard(prepared);
                return;
            }
            List<Lock> driverReadLocks = acquireDriverReadLocks(Set.of(prepared.driverId));
            try {
                try {
                    driverRegistry.getDriver(prepared.driverId);
                } catch (ApiException ex) {
                    discard(prepared);
                    throw ex;
                }
                ManagedPool old = state.current;
                if (old != null) {
                    retirePool(old);
                }
                state.current = new ManagedPool(prepared.pool, prepared.driverId, version);
                state.latestVersion = version;
            } finally {
                releaseDriverLocks(driverReadLocks);
            }
        } finally {
            state.lock.unlock();
        }
    }

    public void discard(PreparedPool prepared) {
        if (prepared != null) {
            prepared.pool.close();
        }
    }

    public void retire(long id) {
        SourceState state = sourceState(id);
        state.lock.lock();
        try {
            retireCurrentLocked(state);
            state.deleted = true;
        } finally {
            state.lock.unlock();
        }
    }

    public void retireDisabled(long id, long version) {
        SourceState state = sourceState(id);
        state.lock.lock();
        try {
            if (version < state.latestVersion) {
                return;
            }
            retireCurrentLocked(state);
            state.latestVersion = version;
        } finally {
            state.lock.unlock();
        }
    }

    public void retireByDriver(long driverId) {
        withDriverWriteLock(driverId, () -> retireByDriverLocked(driverId));
    }

    /**
     * Caller must hold the driver's write lock.
     */
    public void retireByDriverLocked(long driverId) {
        for (SourceState state : sources.values()) {
            ManagedPool current = state.current;
            if (current != null && current.driverId == driverId) {
                retirePool(current);
                state.current = null;
            }
        }
        evictDriverWhenIdle(driverId);
    }

    public boolean awaitPoolsDrained(long driverId, long timeoutMillis) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (true) {
            List<CompletableFuture<Void>> pending = new ArrayList<>();
            for (SourceState state : sources.values()) {
                ManagedPool current = state.current;
                if (current != null && current.driverId == driverId) {
                    return false;
                }
            }
            for (ManagedPool pool : retiringPools) {
                if (pool.driverId == driverId) {
                    pending.add(pool.drained);
                }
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
        SourceState state = sources.get(id);
        return state != null && state.current != null;
    }

    public int retiredPoolCount() {
        return retiringPools.size();
    }

    public Map<Long, PoolMetrics> poolMetrics() {
        Map<Long, PoolMetrics> result = new TreeMap<>();
        for (Map.Entry<Long, SourceState> entry : sources.entrySet()) {
            ManagedPool current = entry.getValue().current;
            if (current == null) {
                continue;
            }
            HikariPoolMXBean bean = current.pool.getHikariPoolMXBean();
            result.put(
                entry.getKey(),
                new PoolMetrics(
                    bean == null ? 0 : bean.getActiveConnections(),
                    bean == null ? 0 : bean.getIdleConnections(),
                    bean == null ? 0 : bean.getTotalConnections(),
                    bean == null ? 0 : bean.getThreadsAwaitingConnection(),
                    current.acquireTimeouts.get(),
                    current.leases.get(),
                    current.pool.getMaximumPoolSize()));
        }
        return result;
    }

    long currentVersion(long id) {
        SourceState state = sources.get(id);
        return state == null ? -1L : state.latestVersion;
    }

    public ConnectionTestResult testConnection(DataSourceRecord record) {
        // Temporary pools must keep the driver alive until the test completes.
        return withDriverReadLocks(driverIds(record), () -> testConnectionLocked(record));
    }

    private ConnectionTestResult testConnectionLocked(DataSourceRecord record) {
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
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        List<ManagedPool> toClose = new ArrayList<>();
        for (SourceState state : sources.values()) {
            ManagedPool current = state.current;
            if (current != null) {
                toClose.add(current);
            }
        }
        toClose.addAll(retiringPools);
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

    private void retireCurrentLocked(SourceState state) {
        ManagedPool old = state.current;
        if (old != null) {
            retirePool(old);
            state.current = null;
        }
    }

    private void retirePool(ManagedPool pool) {
        if (!pool.retiring) {
            pool.retiring = true;
            retiringPools.add(pool);
        }
        scheduleCloseIfIdle(pool);
    }

    private void scheduleCloseIfIdle(ManagedPool pool) {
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
        pool.leases.decrementAndGet();
        scheduleCloseIfIdle(pool);
    }

    private Connection leasedConnection(Connection delegate, ManagedPool pool) {
        AtomicBoolean closed = new AtomicBoolean(false);
        return (Connection) Proxy.newProxyInstance(
            Connection.class.getClassLoader(),
            new Class<?>[] {Connection.class},
            (proxy, method, args) -> {
                String name = method.getName();
                if ("close".equals(name) || "abort".equals(name)) {
                    if (closed.compareAndSet(false, true)) {
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException ex) {
                            throw ex.getTargetException();
                        } finally {
                            try {
                                if ("abort".equals(name)) pool.pool.evictConnection(delegate);
                            } finally {
                                releaseLease(pool);
                            }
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
        for (SourceState state : sources.values()) {
            ManagedPool current = state.current;
            if (current != null && current.driverId == driverId) {
                // A re-enabled driver already has a new current pool. Do not
                // evict its loader; a later disable will schedule the drain.
                return;
            }
        }
        for (ManagedPool pool : retiringPools) {
            if (pool.driverId == driverId) {
                pending.add(pool.drained);
            }
        }
        if (pending.isEmpty()) {
            withDriverWriteLock(driverId, () -> driverRegistry.evictIfDisabled(driverId));
            return;
        }
        CompletableFuture.allOf(pending.toArray(new CompletableFuture[0]))
            .whenComplete((unused, error) -> evictDriverWhenIdle(driverId));
    }

    private SourceState sourceState(long id) {
        return sources.computeIfAbsent(id, ignored -> new SourceState());
    }

    private ReentrantReadWriteLock driverLock(long driverId) {
        return driverLocks.computeIfAbsent(driverId, ignored -> new ReentrantReadWriteLock());
    }

    private List<Lock> acquireDriverReadLocks(Collection<Long> driverIds) {
        List<Long> sortedIds = driverIds.stream()
            .filter(Objects::nonNull)
            .distinct()
            .sorted()
            .toList();
        List<Lock> locks = new ArrayList<>(sortedIds.size());
        for (Long driverId : sortedIds) {
            Lock lock = driverLock(driverId).readLock();
            lock.lock();
            locks.add(lock);
        }
        return locks;
    }

    private void releaseDriverLocks(List<Lock> locks) {
        for (int i = locks.size() - 1; i >= 0; i--) {
            locks.get(i).unlock();
        }
    }

    private static Set<Long> driverIds(DataSourceRecord record) {
        return record.driverId() == null ? Set.of() : Set.of(record.driverId());
    }

    private static long driverIdOf(DataSourceRecord record) {
        return record.driverId() == null ? -1L : record.driverId();
    }

    private static long validationTimeout(int connectionTimeoutMs) {
        return Math.max(250, Math.min(3000, connectionTimeoutMs - 500L));
    }

    private static boolean isPoolAcquireTimeout(Throwable throwable) {
        if (!(throwable instanceof SQLTransientConnectionException sql)) {
            return false;
        }
        String message = sql.getMessage();
        return message != null
            && message.toLowerCase(java.util.Locale.ROOT).contains("connection is not available");
    }

    public record PoolMetrics(
        int activeConnections,
        int idleConnections,
        int totalConnections,
        int threadsAwaitingConnection,
        long acquireTimeouts,
        int leases,
        int poolMax
    ) {
    }

    public static final class PreparedPool {
        private final HikariDataSource pool;
        private final long driverId;

        private PreparedPool(HikariDataSource pool, long driverId) {
            this.pool = pool;
            this.driverId = driverId;
        }
    }

    private static final class SourceState {
        private final ReentrantLock lock = new ReentrantLock();
        private volatile ManagedPool current;
        private volatile long latestVersion = -1L;
        private volatile boolean deleted;
    }

    private static final class ManagedPool {
        private final HikariDataSource pool;
        private final long driverId;
        private final long version;
        private final AtomicInteger leases = new AtomicInteger();
        private final AtomicLong acquireTimeouts = new AtomicLong();
        private final AtomicBoolean closing = new AtomicBoolean(false);
        private final CompletableFuture<Void> drained = new CompletableFuture<>();
        private volatile boolean retiring;

        private ManagedPool(HikariDataSource pool, long driverId, long version) {
            this.pool = pool;
            this.driverId = driverId;
            this.version = version;
        }
    }
}
