package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.driver.DriverInstanceDataSource;
import com.harrystation.ingest.driver.JdbcDriverRegistry;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DataSourceRegistry {

    private record PoolHolder(HikariDataSource pool, long driverId, long version) {
    }

    private final DataSourceRepository repository;
    private final CryptoService cryptoService;
    private final JdbcDriverRegistry driverRegistry;
    private final Map<Long, PoolHolder> pools = new ConcurrentHashMap<>();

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
        PoolHolder holder = pools.compute(id, (key, existing) -> {
            if (existing != null
                && existing.version() == record.version()
                && existing.driverId() == (record.driverId() == null ? -1 : record.driverId())) {
                return existing;
            }
            if (existing != null) {
                existing.pool().close();
            }
            HikariDataSource pool = createPool(record);
            return new PoolHolder(pool, record.driverId() == null ? -1 : record.driverId(), record.version());
        });
        return holder.pool().getConnection();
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

    public void evict(long id) {
        PoolHolder holder = pools.remove(id);
        if (holder != null) {
            holder.pool().close();
        }
    }

    public void evictByDriver(long driverId) {
        pools.entrySet().removeIf(entry -> {
            if (entry.getValue().driverId() != driverId) {
                return false;
            }
            entry.getValue().pool().close();
            return true;
        });
    }

    public boolean hasPool(long id) {
        return pools.containsKey(id);
    }

    @PreDestroy
    public void closeAll() {
        for (PoolHolder holder : pools.values()) {
            holder.pool().close();
        }
        pools.clear();
    }

    private HikariDataSource createPool(DataSourceRecord record) {
        HikariConfig config = new HikariConfig();
        config.setDataSource(buildDriverDataSource(record));
        config.setMaximumPoolSize(record.poolMax());
        config.setMinimumIdle(record.poolMin());
        config.setConnectionTimeout(record.connectionTimeoutMs());
        config.setValidationTimeout(validationTimeout(record.connectionTimeoutMs()));
        config.setInitializationFailTimeout(-1);
        config.setPoolName("ingest-ds-" + record.id());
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

    private static long validationTimeout(int connectionTimeoutMs) {
        return Math.max(250, Math.min(3000, connectionTimeoutMs - 500L));
    }
}
