package com.harrystation.ingest.datasource;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.CryptoService;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class DataSourceService {

    private final DataSourceRepository repository;
    private final DataSourceRegistry registry;
    private final CryptoService cryptoService;

    public DataSourceService(DataSourceRepository repository, DataSourceRegistry registry, CryptoService cryptoService) {
        this.repository = repository;
        this.registry = registry;
        this.cryptoService = cryptoService;
    }

    public List<DataSourceResponse> list() {
        return repository.findAll().stream().map(DataSourceResponse::from).toList();
    }

    public DataSourceResponse get(long id) {
        return DataSourceResponse.from(findById(id));
    }

    public DataSourceResponse create(DataSourceRequest request) {
        DataSourceRecord record = buildRecord(null, request);
        long id = repository.insert(record);
        return get(id);
    }

    public DataSourceResponse update(long id, DataSourceRequest request) {
        DataSourceRecord existing = findById(id);
        DataSourceRecord record = buildRecord(existing, request);
        repository.update(record);
        registry.evict(id);
        return get(id);
    }

    public void delete(long id) {
        findById(id);
        if (repository.deleteById(id) == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "数据源不存在");
        }
        registry.evict(id);
    }

    public String testConnection(TestConnectionRequest request) {
        DataSourceRecord existing = request.id() == null ? null : findById(request.id());
        String dbTypeValue = request.dbType() != null
            ? request.dbType()
            : (existing == null ? null : existing.dbType());
        DbType type = DbType.from(dbTypeValue);
        String host = request.host() != null ? request.host() : (existing == null ? null : existing.host());
        Integer port = request.port() != null ? request.port() : (existing == null ? null : existing.port());
        String dbName = request.dbName() != null ? request.dbName() : (existing == null ? null : existing.dbName());
        String jdbcUrl = request.jdbcUrl() != null ? request.jdbcUrl() : (existing == null ? null : existing.jdbcUrl());
        String username = request.username() != null ? request.username() : (existing == null ? null : existing.username());
        String password;
        if (request.password() != null && !request.password().isEmpty()) {
            password = request.password();
        } else {
            password = existing == null ? "" : cryptoService.decrypt(existing.passwordCipher());
        }
        String resolvedJdbcUrl = type.resolveJdbcUrl(host, port, dbName, jdbcUrl);
        String databaseInfo = registry.testConnection(type, resolvedJdbcUrl, username, password);
        return "连接成功: " + databaseInfo;
    }

    public List<String> listTables(long id) {
        findById(id);
        return registry.listTables(id);
    }

    private DataSourceRecord findById(long id) {
        return repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "数据源不存在"));
    }

    private DataSourceRecord buildRecord(DataSourceRecord existing, DataSourceRequest request) {
        if (request.name() == null || request.name().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "数据源名称不能为空");
        }
        DbType type = DbType.from(request.dbType());
        String host = trimToNull(request.host());
        String dbName = trimToNull(request.dbName());
        String username = trimToNull(request.username());
        String jdbcUrlInput = request.jdbcUrl();
        String resolvedJdbcUrl = type.resolveJdbcUrl(host, request.port(), dbName, jdbcUrlInput);

        String passwordCipher;
        if (request.password() != null && !request.password().isEmpty()) {
            passwordCipher = cryptoService.encrypt(request.password());
        } else if (existing != null) {
            passwordCipher = existing.passwordCipher();
        } else {
            passwordCipher = "";
        }

        boolean enabled = request.enabled() != null
            ? request.enabled()
            : (existing == null || existing.enabled());

        return new DataSourceRecord(
            existing == null ? null : existing.id(),
            request.name().trim(),
            type.code(),
            host,
            request.port(),
            dbName,
            resolvedJdbcUrl,
            username,
            passwordCipher == null ? "" : passwordCipher,
            enabled,
            existing == null ? null : existing.createdAt(),
            existing == null ? null : existing.updatedAt()
        );
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
