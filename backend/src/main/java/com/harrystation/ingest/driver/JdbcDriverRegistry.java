package com.harrystation.ingest.driver;

import com.harrystation.ingest.common.ApiException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Driver;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Owns loaded Driver instances and their uploaded-jar class loaders.
 * No dynamic driver is registered with DriverManager.
 */
@Component
public class JdbcDriverRegistry {

    private static final Logger log = LoggerFactory.getLogger(JdbcDriverRegistry.class);

    private final JdbcDriverRepository repository;
    private final Map<Long, LoadedDriver> loadedDrivers = new ConcurrentHashMap<>();

    public JdbcDriverRegistry(JdbcDriverRepository repository) {
        this.repository = repository;
    }

    public Driver getDriver(long driverId) {
        JdbcDriverRecord record = repository.findById(driverId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "驱动不存在"));
        if (!record.enabled()) {
            // Do not close the loader here: retired pools may still have
            // in-flight connections. DataSourceRegistry evicts it after drain.
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DRIVER_DISABLED", "驱动已停用");
        }
        LoadedDriver cached = loadedDrivers.get(driverId);
        if (cached != null) {
            return cached.driver();
        }
        LoadedDriver loaded = load(record);
        LoadedDriver existing = loadedDrivers.putIfAbsent(driverId, loaded);
        if (existing != null) {
            loaded.close();
            return existing.driver();
        }
        return loaded.driver();
    }

    public void validateJar(Path jarPath, String driverClass) {
        try (DriverClassLoader loader = new DriverClassLoader(
            new URL[] {jarPath.toUri().toURL()},
            getClass().getClassLoader())) {
            instantiate(loader, driverClass);
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError ex) {
            log.warn("Uploaded JDBC driver validation failed for class {}", driverClass, ex);
            throw driverLoadFailed();
        }
    }

    public void evict(long driverId) {
        LoadedDriver loaded = loadedDrivers.remove(driverId);
        if (loaded != null) {
            loaded.close();
        }
    }

    /**
     * Called after all pools for a driver have drained. Re-check the current
     * record so a driver that was re-enabled while old transactions were
     * finishing keeps its loader.
     */
    public void evictIfDisabled(long driverId) {
        JdbcDriverRecord record = repository.findById(driverId).orElse(null);
        if (record == null || !record.enabled()) {
            evict(driverId);
        }
    }

    public boolean isLoaded(long driverId) {
        return loadedDrivers.containsKey(driverId);
    }

    @PreDestroy
    public void closeAll() {
        for (LoadedDriver loaded : loadedDrivers.values()) {
            loaded.close();
        }
        loadedDrivers.clear();
    }

    private LoadedDriver load(JdbcDriverRecord record) {
        try {
            if (record.builtin()) {
                ClassLoader loader = getClass().getClassLoader();
                Driver driver = instantiate(loader, record.driverClass());
                return LoadedDriver.withoutLoader(driver);
            }
            if (record.jarStoredPath() == null || record.jarStoredPath().isBlank()) {
                throw new IllegalStateException("missing driver jar path");
            }
            Path jarPath = Path.of(record.jarStoredPath());
            if (!Files.isRegularFile(jarPath)) {
                throw new IllegalStateException("driver jar file is missing");
            }
            DriverClassLoader loader = new DriverClassLoader(
                new URL[] {jarPath.toUri().toURL()},
                getClass().getClassLoader());
            try {
                Driver driver = instantiate(loader, record.driverClass());
                return LoadedDriver.withLoader(driver, loader);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                loader.close();
                throw ex;
            }
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError ex) {
            log.warn("Failed to load JDBC driver id={}, class={}", record.id(), record.driverClass(), ex);
            throw driverLoadFailed();
        }
    }

    private static Driver instantiate(ClassLoader loader, String driverClass)
        throws ReflectiveOperationException {
        Class<?> type = Class.forName(driverClass, true, loader);
        if (!Driver.class.isAssignableFrom(type)) {
            throw new IllegalArgumentException("Driver class must implement java.sql.Driver");
        }
        Object instance = type.getDeclaredConstructor().newInstance();
        return (Driver) instance;
    }

    private static ApiException driverLoadFailed() {
        return new ApiException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "DRIVER_LOAD_FAILED",
            "驱动加载失败，请确认驱动 jar 与驱动类正确");
    }

    private static final class LoadedDriver {
        private final Driver driver;
        private final AutoCloseable closeable;

        private LoadedDriver(Driver driver, AutoCloseable closeable) {
            this.driver = driver;
            this.closeable = closeable;
        }

        private static LoadedDriver withoutLoader(Driver driver) {
            return new LoadedDriver(driver, null);
        }

        private static LoadedDriver withLoader(Driver driver, DriverClassLoader loader) {
            return new LoadedDriver(driver, loader);
        }

        private Driver driver() {
            return driver;
        }

        private void close() {
            if (closeable != null) {
                try {
                    closeable.close();
                } catch (Exception ex) {
                    log.warn("Failed to close driver class loader", ex);
                }
            }
        }
    }
}
