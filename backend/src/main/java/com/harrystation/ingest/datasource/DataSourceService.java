package com.harrystation.ingest.datasource;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.common.CryptoService;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.DataExecutionPool;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.driver.JdbcDriverRecord;
import com.harrystation.ingest.driver.JdbcDriverRepository;
import com.harrystation.ingest.metadata.ColumnListResponse;
import com.harrystation.ingest.metadata.MetadataService;
import com.harrystation.ingest.metadata.TableListResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class DataSourceService {

    private final DataSourceRepository repository;
    private final DataSourceRegistry registry;
    private final CryptoService cryptoService;
    private final JdbcDriverRepository driverRepository;
    private final SystemConfigService configService;
    private final MetadataService metadataService;
    private final DataExecutionPool executionPool;
    private final AdminAuditService auditService;

    public DataSourceService(
        DataSourceRepository repository,
        DataSourceRegistry registry,
        CryptoService cryptoService,
        JdbcDriverRepository driverRepository,
        SystemConfigService configService,
        MetadataService metadataService,
        DataExecutionPool executionPool,
        AdminAuditService auditService
    ) {
        this.repository = repository;
        this.registry = registry;
        this.cryptoService = cryptoService;
        this.driverRepository = driverRepository;
        this.configService = configService;
        this.metadataService = metadataService;
        this.executionPool = executionPool;
        this.auditService = auditService;
    }

    public List<DataSourceResponse> list() {
        Map<Long, String> driverNames = new HashMap<>();
        for (JdbcDriverRecord driver : driverRepository.findAll()) {
            driverNames.put(driver.id(), driver.name());
        }
        return repository.findAll().stream()
            .map(record -> DataSourceResponse.from(
                record,
                record.driverId() == null ? null : driverNames.get(record.driverId())))
            .toList();
    }

    public PageResponse<DataSourceResponse> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String name,
        Long driverId,
        Boolean enabled
    ) {
        PageResponse<DataSourceRecord> result = repository.page(
            page, pageSize, sort, direction, name, driverId, enabled);
        Map<Long, String> driverNames = new HashMap<>();
        for (JdbcDriverRecord driver : driverRepository.findAll()) {
            driverNames.put(driver.id(), driver.name());
        }
        return PageResponse.of(
            result.items().stream()
                .map(record -> DataSourceResponse.from(
                    record,
                    record.driverId() == null ? null : driverNames.get(record.driverId())))
                .toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public DataSourceResponse get(long id) {
        return toResponse(findById(id));
    }

    public DataSourceResponse create(DataSourceRequest request) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求体不能为空");
        }
        if (request.driverId() == null) {
            return createUnlocked(request);
        }
        return registry.withDriverReadLocks(Set.of(request.driverId()), () -> createUnlocked(request));
    }

    private DataSourceResponse createUnlocked(DataSourceRequest request) {
        DataSourceRecord record = build(null, request);
        long id;
        try {
            id = repository.insert(record);
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "数据源名称已存在");
        }
        DataSourceResponse response = get(id);
        auditService.noteSuccess(
            "DATASOURCE_CREATE",
            "data_source",
            Long.toString(id),
            "name=" + record.name() + ", driverId=" + record.driverId()
                + ", enabled=" + record.enabled()
                + ", allowedOperations=" + record.allowedOperations()
                + ", allowTableInfo=" + record.allowTableInfo());
        return response;
    }

    public DataSourceResponse update(long id, DataSourceRequest request) {
        if (request == null || request.version() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "更新数据源必须提供 version");
        }
        return registry.withSourceLock(id, () -> {
            DataSourceRecord existing = findById(id);
            if (existing.version() != request.version()) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "数据源已被其他操作修改，请刷新后重试");
            }
            Set<Long> driverIds = new HashSet<>();
            if (existing.driverId() != null) {
                driverIds.add(existing.driverId());
            }
            if (request.driverId() != null) {
                driverIds.add(request.driverId());
            }
            return registry.withDriverReadLocks(driverIds, () -> updateUnlocked(id, existing, request));
        });
    }

    private DataSourceResponse updateUnlocked(long id, DataSourceRecord existing, DataSourceRequest request) {
        DataSourceRecord record = build(existing, request);
        DataSourceRegistry.PreparedPool prepared = record.enabled() ? registry.preparePool(record) : null;
        int updated;
        try {
            updated = repository.update(record, request.version());
        } catch (DataIntegrityViolationException ex) {
            registry.discard(prepared);
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "数据源名称已存在");
        } catch (RuntimeException ex) {
            registry.discard(prepared);
            throw ex;
        }
        if (updated == 0) {
            registry.discard(prepared);
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "数据源已被其他操作修改，请刷新后重试");
        }
        if (record.enabled()) {
            registry.activate(id, prepared, existing.version() + 1);
        } else {
            registry.retireDisabled(id, existing.version() + 1);
        }
        executionPool.onDataSourceChanged(record);
        DataSourceResponse response = get(id);
        auditService.noteSuccess(
            "DATASOURCE_UPDATE",
            "data_source",
            Long.toString(id),
            "name=" + record.name() + ", driverId=" + record.driverId()
                + ", enabled=" + record.enabled() + ", version=" + response.version()
                + ", allowedOperations=" + record.allowedOperations()
                + ", allowTableInfo=" + record.allowTableInfo());
        return response;
    }

    public void delete(long id) {
        registry.withSourceLock(id, () -> {
            DataSourceRecord existing = findById(id);
            Set<Long> driverIds = existing.driverId() == null ? Set.of() : Set.of(existing.driverId());
            registry.withDriverReadLocks(driverIds, () -> {
                if (hasReferences(id)) {
                    throw dataSourceInUse(id);
                }
                try {
                    if (repository.deleteById(id) == 0) {
                        throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在");
                    }
                } catch (DataIntegrityViolationException ex) {
                    // A grant/token/template/key can be inserted after the
                    // reference counts but before this delete. The FK protects
                    // the data; map the database race to the documented 409.
                    throw dataSourceInUse(id);
                }
                registry.retire(id);
                executionPool.onDataSourceDeleted(id);
                auditService.noteSuccess(
                    "DATASOURCE_DELETE",
                    "data_source",
                    Long.toString(id),
                    "name=" + existing.name());
                return null;
            });
            return null;
        });
    }

    private boolean hasReferences(long id) {
        return repository.countApiTokenRefs(id) > 0
            || repository.countEndpointTemplateRefs(id) > 0
            || repository.countLegacyApiKeyRefs(id) > 0
            || repository.countGrantRefs(id) > 0;
    }

    private ApiException dataSourceInUse(long id) {
        long tokens = repository.countApiTokenRefs(id);
        long templates = repository.countEndpointTemplateRefs(id);
        long legacyKeys = repository.countLegacyApiKeyRefs(id);
        long grants = repository.countGrantRefs(id);
        return new ApiException(
            HttpStatus.CONFLICT,
            "DATASOURCE_IN_USE",
            "数据源仍被 token、endpoint 模板、旧 API Key 或用户授权引用",
            null,
            null,
            null,
            Map.of(
                "apiTokens", tokens,
                "endpointTemplates", templates,
                "legacyApiKeys", legacyKeys,
                "dataSourceGrants", grants));
    }

    public ConnectionTestResponse testUnsaved(TestConnectionRequest request) {
        if (request == null || request.driverId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择驱动");
        }
        String jdbcUrl = requireText(request.jdbcUrl(), "JDBC URL 不能为空", 1000);
        JdbcUrlPolicy.rejectEmbeddedCredentials(jdbcUrl);
        JdbcDriverRecord driver = requireEnabledDriver(request.driverId());
        int timeout = validateTimeout(request.connectionTimeoutMs());
        DataSourceRecord transientRecord = new DataSourceRecord(
            null,
            "connection-test",
            driver.code(),
            driver.id(),
            jdbcUrl,
            trimToNull(request.username()),
            request.password() == null ? "" : cryptoService.encrypt(request.password()),
            WritePolicy.REQUIRE_TRANSACTION,
            1,
            0,
            1,
            timeout,
            null,
            true,
            0,
            null,
            null);
        return ConnectionTestResponse.from(registry.testConnection(transientRecord));
    }

    public ConnectionTestResponse testSaved(long id) {
        return ConnectionTestResponse.from(registry.testConnection(findById(id)));
    }

    public TableListResponse listTables(long id, String catalog, String schema) {
        findById(id);
        return metadataService.listTables(id, catalog, schema);
    }

    public ColumnListResponse listColumns(long id, String catalog, String schema, String table) {
        findById(id);
        return metadataService.listColumns(id, catalog, schema, table);
    }

    private DataSourceRecord build(DataSourceRecord existing, DataSourceRequest request) {
        JdbcDriverRecord driver = requireEnabledDriver(
            request.driverId() != null ? request.driverId() : (existing == null ? null : existing.driverId()));

        String name = requireText(
            request.name() != null ? request.name() : (existing == null ? null : existing.name()),
            "数据源名称不能为空",
            128);
        String jdbcUrl = requireText(
            request.jdbcUrl() != null ? request.jdbcUrl() : (existing == null ? null : existing.jdbcUrl()),
            "JDBC URL 不能为空",
            1000);
        JdbcUrlPolicy.rejectEmbeddedCredentials(jdbcUrl);

        String username = request.username() != null
            ? trimToNull(request.username())
            : (existing == null ? null : existing.username());

        String passwordCipher;
        if (existing == null) {
            passwordCipher = request.password() == null ? "" : cryptoService.encrypt(request.password());
        } else {
            PasswordAction action = request.passwordAction() == null ? PasswordAction.KEEP : request.passwordAction();
            if (action == PasswordAction.REPLACE) {
                if (request.password() == null) {
                    throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "passwordAction=REPLACE 时必须提供 password");
                }
                passwordCipher = cryptoService.encrypt(request.password());
            } else {
                if (request.password() != null) {
                    throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "passwordAction=KEEP 时不能同时提供 password");
                }
                passwordCipher = existing.passwordCipher();
            }
        }

        WritePolicy writePolicy = request.writePolicy() != null
            ? request.writePolicy()
            : (existing == null ? WritePolicy.REQUIRE_TRANSACTION : existing.writePolicy());
        int poolMax = request.poolMax() != null
            ? request.poolMax()
            : (existing == null
                ? configService.getInt(ConfigKeys.DATASOURCE_POOL_MAX, 5)
                : existing.poolMax());
        int poolMin = request.poolMin() != null
            ? request.poolMin()
            : (existing == null
                ? configService.getInt(ConfigKeys.DATASOURCE_POOL_MIN, 0)
                : existing.poolMin());
        int maxConcurrency = request.maxConcurrency() != null
            ? request.maxConcurrency()
            : (existing == null
                ? configService.getInt(ConfigKeys.DATASOURCE_DEFAULT_CONCURRENCY, 5)
                : existing.maxConcurrency());
        int connectionTimeoutMs = validateTimeout(
            request.connectionTimeoutMs() != null
                ? request.connectionTimeoutMs()
                : (existing == null ? 3000 : existing.connectionTimeoutMs()));
        if (poolMax < 1 || poolMax > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "poolMax 范围为 1-100");
        }
        if (poolMin < 0 || poolMin > poolMax) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "poolMin 范围为 0-poolMax");
        }
        if (maxConcurrency < 1 || maxConcurrency > poolMax) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "maxConcurrency 范围为 1-poolMax");
        }
        String timezone = request.timezone() != null
            ? trimToNull(request.timezone())
            : (existing == null ? null : existing.timezone());
        if (timezone != null && timezone.length() > 64) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "时区不能超过 64 个字符");
        }
        boolean enabled = request.enabled() != null
            ? request.enabled()
            : (existing == null || existing.enabled());

        List<DataOperation> allowedOperations;
        boolean allowTableInfo;
        if (existing == null) {
            allowedOperations = request.allowedOperations() == null
                ? DataSourceRecord.ALL_OPERATIONS
                : normalizeOperations(request.allowedOperations());
            allowTableInfo = Boolean.TRUE.equals(request.allowTableInfo());
        } else {
            allowedOperations = request.allowedOperations() == null
                ? existing.allowedOperations()
                : normalizeOperations(request.allowedOperations());
            allowTableInfo = request.allowTableInfo() == null
                ? existing.allowTableInfo()
                : request.allowTableInfo();
        }
        if (allowedOperations.isEmpty() && !allowTableInfo) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "数据源至少需要一项能力：CRUD 操作或 table-info");
        }

        return new DataSourceRecord(
            existing == null ? null : existing.id(),
            name,
            driver.code(),
            driver.id(),
            jdbcUrl,
            username,
            passwordCipher,
            writePolicy,
            poolMax,
            poolMin,
            maxConcurrency,
            connectionTimeoutMs,
            timezone,
            enabled,
            existing == null ? 0 : existing.version(),
            existing == null ? null : existing.createdAt(),
            existing == null ? null : existing.updatedAt(),
            allowedOperations,
            allowTableInfo);
    }

    private static List<DataOperation> normalizeOperations(List<DataOperation> rawOperations) {
        Set<DataOperation> unique = new LinkedHashSet<>();
        for (DataOperation operation : rawOperations) {
            if (operation == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许操作不能为空");
            }
            if (!unique.add(operation)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许操作不能重复");
            }
        }
        return new ArrayList<>(unique);
    }

    private DataSourceResponse toResponse(DataSourceRecord record) {
        String driverName = record.driverId() == null
            ? null
            : driverRepository.findById(record.driverId()).map(JdbcDriverRecord::name).orElse(null);
        return DataSourceResponse.from(record, driverName);
    }

    private DataSourceRecord findById(long id) {
        return repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
    }

    private JdbcDriverRecord requireEnabledDriver(Long driverId) {
        if (driverId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择驱动");
        }
        JdbcDriverRecord driver = driverRepository.findById(driverId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "驱动不存在"));
        if (!driver.enabled()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DRIVER_DISABLED", "驱动已停用");
        }
        return driver;
    }

    private static int validateTimeout(Integer timeoutMs) {
        int value = timeoutMs == null ? 3000 : timeoutMs;
        if (value < 500 || value > 60000) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "connectionTimeoutMs 范围为 500-60000");
        }
        return value;
    }

    private static String requireText(String raw, String message, int maxLength) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
        }
        if (value.length() > maxLength) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "字段长度超过上限");
        }
        return value;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
