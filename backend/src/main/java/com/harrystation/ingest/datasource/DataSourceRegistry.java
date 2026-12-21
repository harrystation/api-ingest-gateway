package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.CryptoService;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class DataSourceRegistry {

    private static final String[] TABLE_TYPES = {"TABLE", "BASE TABLE", "VIEW"};
    private static final int MAX_TABLE_MESSAGE_LENGTH = 300;

    private final DataSourceRepository repository;
    private final CryptoService cryptoService;
    private final ConcurrentHashMap<Long, HikariDataSource> pools = new ConcurrentHashMap<>();

    public DataSourceRegistry(DataSourceRepository repository, CryptoService cryptoService) {
        this.repository = repository;
        this.cryptoService = cryptoService;
    }

    public Connection getConnection(long id) throws SQLException {
        return pools.computeIfAbsent(id, this::createPool).getConnection();
    }

    public void evict(long id) {
        HikariDataSource pool = pools.remove(id);
        if (pool != null) {
            pool.close();
        }
    }

    @PreDestroy
    public void closeAll() {
        for (HikariDataSource pool : pools.values()) {
            pool.close();
        }
        pools.clear();
    }

    public String testConnection(DbType type, String jdbcUrl, String username, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setDriverClassName(type.driverClassName());
        if (username != null) {
            config.setUsername(username);
        }
        config.setPassword(password == null ? "" : password);
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(5_000);
        config.setValidationTimeout(3_000);
        config.setInitializationFailTimeout(5_000);
        config.setPoolName("ingest-test-" + type.code());
        try (HikariDataSource ds = new HikariDataSource(config);
             Connection connection = ds.getConnection()) {
            DatabaseMetaData metaData = connection.getMetaData();
            return metaData.getDatabaseProductName() + " " + metaData.getDatabaseProductVersion();
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "连接失败: " + rootMessage(ex));
        }
    }

    public List<String> listTables(long id) {
        try (Connection connection = getConnection(id)) {
            String catalog = connection.getCatalog();
            String schema = null;
            try {
                schema = connection.getSchema();
            } catch (SQLException ignored) {
                // Some drivers do not support getSchema().
            }
            TreeSet<String> tables = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            try (ResultSet rs = connection.getMetaData().getTables(catalog, schema, "%", TABLE_TYPES)) {
                while (rs.next()) {
                    String table = rs.getString("TABLE_NAME");
                    if (table != null && !table.isBlank()) {
                        tables.add(table);
                    }
                }
            }
            return new ArrayList<>(tables);
        } catch (SQLException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "读取表清单失败: " + rootMessage(ex));
        }
    }

    private HikariDataSource createPool(long id) {
        DataSourceRecord record = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "数据源不存在"));
        if (!record.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "数据源已停用");
        }
        DbType type = DbType.from(record.dbType());
        String jdbcUrl = type.resolveJdbcUrl(record.host(), record.port(), record.dbName(), record.jdbcUrl());
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setDriverClassName(type.driverClassName());
        if (record.username() != null) {
            config.setUsername(record.username());
        }
        config.setPassword(cryptoService.decrypt(record.passwordCipher()));
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(5_000);
        config.setValidationTimeout(3_000);
        config.setInitializationFailTimeout(-1);
        config.setPoolName("ingest-ds-" + id);
        return new HikariDataSource(config);
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            message = current.getClass().getSimpleName();
        }
        return message.length() > MAX_TABLE_MESSAGE_LENGTH
            ? message.substring(0, MAX_TABLE_MESSAGE_LENGTH)
            : message;
    }
}
