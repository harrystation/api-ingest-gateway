package com.harrystation.ingest.token;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.input.InputPluginDescriptor;
import com.harrystation.ingest.input.InputPluginRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class ApiTokenService {

    private record TokenConfig(
        String name,
        long dataSourceId,
        String inputPluginCode,
        List<TableIdentity> allowedTables,
        List<DataOperation> allowedOperations,
        boolean allowTableInfo,
        boolean enabled,
        Instant expiresAt
    ) {
    }

    private final ApiTokenRepository repository;
    private final ApiTokenCodec codec;
    private final DataSourceRepository dataSourceRepository;
    private final InputPluginRegistry pluginRegistry;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final AdminAuditService auditService;
    private final ApiTokenSecrets secrets;
    private final ApiTokenResponseMapper responses;
    private final UserTokenService userTokenService;

    public ApiTokenService(
        ApiTokenRepository repository,
        ApiTokenCodec codec,
        DataSourceRepository dataSourceRepository,
        InputPluginRegistry pluginRegistry,
        TransactionTemplate transactionTemplate,
        Clock clock,
        AdminAuditService auditService,
        ApiTokenSecrets secrets,
        ApiTokenResponseMapper responses,
        UserTokenService userTokenService
    ) {
        this.repository = repository;
        this.codec = codec;
        this.dataSourceRepository = dataSourceRepository;
        this.pluginRegistry = pluginRegistry;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.auditService = auditService;
        this.secrets = secrets;
        this.responses = responses;
        this.userTokenService = userTokenService;
    }

    public List<ApiTokenResponse> list() {
        return repository.findAll().stream().map(responses::toResponse).toList();
    }

    public PageResponse<ApiTokenResponse> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String name,
        Long dataSourceId,
        Boolean enabled,
        Boolean revoked
    ) {
        return page(page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, null, null, null);
    }

    public PageResponse<ApiTokenResponse> page(int page, int pageSize, String sort, String direction,
        String name, Long dataSourceId, Boolean enabled, Boolean revoked, String filterStatus) {
        return page(page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, filterStatus, null, null);
    }

    public PageResponse<ApiTokenResponse> page(int page, int pageSize, String sort, String direction,
        String name, Long dataSourceId, Boolean enabled, Boolean revoked, String filterStatus,
        String ownerType, Long ownerUserId) {
        PageResponse<ApiTokenRecord> result = repository.page(
            page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, filterStatus,
            ownerType, ownerUserId);
        return PageResponse.of(
            result.items().stream().map(responses::toResponse).toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public ApiTokenResponse get(long id) {
        return responses.toResponse(require(id));
    }

    public ApiTokenSecretResponse create(ApiTokenRequest request) {
        TokenConfig config = validateConfig(request, null);
        return transactionTemplate.execute(status -> {
            lockDataSources(config.dataSourceId());
            DataSourceRecord lockedDataSource = dataSourceRepository.findById(config.dataSourceId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
            if (!lockedDataSource.enabled()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DATASOURCE_DISABLED", "数据源已停用");
            }
            validateAdminCapabilities(config.allowedOperations(), config.allowTableInfo(), lockedDataSource);
            String rawToken = secrets.newRawToken();
            long id = repository.insert(new ApiTokenRecord(
                null,
                config.name(),
                config.dataSourceId(),
                config.inputPluginCode(),
                secrets.hash(rawToken),
                secrets.tokenPrefix(rawToken),
                codec.writeTables(config.allowedTables()),
                codec.writeOperations(config.allowedOperations()),
                config.enabled(),
                config.expiresAt(),
                null,
                null,
                null,
                null,
                "ADMIN",
                null,
                null,
                null,
                config.allowTableInfo()));
            ApiTokenResponse response = responses.toResponse(require(id));
            auditService.recordSuccess(
                "TOKEN_CREATE",
                "api_token",
                Long.toString(id),
                "name=" + response.name() + ", prefix=" + response.tokenPrefix() + ", ownerType=ADMIN");
            return new ApiTokenSecretResponse(rawToken, response);
        });
    }

    public ApiTokenResponse update(long id, ApiTokenRequest request) {
        ApiTokenRecord snapshot = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
        if (snapshot.isUserOwned()) {
            return userTokenService.updateAsAdmin(id, request);
        }
        TokenConfig preConfig = validateConfig(request, snapshot);
        return transactionTemplate.execute(status -> {
            lockDataSources(snapshot.dataSourceId(), preConfig.dataSourceId());
            ApiTokenRecord existing = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
            if (existing.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能重新启用或修改");
            }
            TokenConfig config = validateConfig(request, existing);
            ApiTokenRecord updated = new ApiTokenRecord(
                existing.id(),
                config.name(),
                config.dataSourceId(),
                config.inputPluginCode(),
                existing.tokenHash(),
                existing.tokenPrefix(),
                codec.writeTables(config.allowedTables()),
                codec.writeOperations(config.allowedOperations()),
                config.enabled(),
                config.expiresAt(),
                existing.revokedAt(),
                existing.lastUsedAt(),
                existing.createdAt(),
                existing.updatedAt(),
                "ADMIN",
                null,
                null,
                null,
                config.allowTableInfo());
            if (repository.update(updated) == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在");
            }
            ApiTokenResponse response = responses.toResponse(require(id));
            auditService.recordSuccess(
                "TOKEN_UPDATE",
                "api_token",
                Long.toString(id),
                "name=" + response.name() + ", prefix=" + response.tokenPrefix()
                    + ", ownerType=ADMIN, enabled=" + response.enabled());
            return response;
        });
    }

    public void archive(List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择1至100个已撤销Token");
        }
        List<Long> ordered = ids.stream().distinct().sorted().toList();
        transactionTemplate.executeWithoutResult(status -> {
            for (long id : ordered) {
                ApiTokenRecord token = repository.findByIdForUpdate(id)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
                if (!token.revoked()) {
                    throw new ApiException(HttpStatus.CONFLICT, "TOKEN_NOT_REVOKED", "请先撤销Token再删除");
                }
                repository.archive(id);
                auditService.recordSuccess(
                    "TOKEN_DELETE",
                    "api_token",
                    Long.toString(id),
                    "revoked token removed from list; history retained");
            }
        });
    }

    public void revoke(long id) {
        transactionTemplate.executeWithoutResult(status -> {
            ApiTokenRecord existing = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
            if (!existing.revoked()) {
                repository.revoke(id);
            }
            auditService.recordSuccess(
                "TOKEN_REVOKE",
                "api_token",
                Long.toString(id),
                "name=" + existing.name() + ", prefix=" + existing.tokenPrefix()
                    + ", ownerType=" + existing.ownerType());
        });
    }

    public ApiTokenSecretResponse rotate(long id) {
        ApiTokenRecord snapshot = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
        if (snapshot.isUserOwned()) {
            return userTokenService.rotateAsAdmin(id);
        }
        return transactionTemplate.execute(status -> {
            lockDataSources(snapshot.dataSourceId());
            ApiTokenRecord existing = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
            if (existing.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能轮换");
            }
            if (existing.expiredAt(clock.instant())) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_EXPIRED", "Token 已过期，请创建新 Token");
            }
            TokenConfig config = validateExisting(existing);
            String rawToken = secrets.newRawToken();
            long newId = repository.insert(new ApiTokenRecord(
                null,
                existing.name(),
                existing.dataSourceId(),
                existing.inputPluginCode(),
                secrets.hash(rawToken),
                secrets.tokenPrefix(rawToken),
                codec.writeTables(config.allowedTables()),
                codec.writeOperations(config.allowedOperations()),
                existing.enabled(),
                existing.expiresAt(),
                null,
                null,
                null,
                null,
                "ADMIN",
                null,
                null,
                null,
                config.allowTableInfo()));
            if (repository.revoke(id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 状态已发生变化");
            }
            ApiTokenResponse response = responses.toResponse(require(newId));
            auditService.recordSuccess(
                "TOKEN_ROTATE",
                "api_token",
                Long.toString(newId),
                "oldId=" + id + ", name=" + response.name()
                    + ", prefix=" + response.tokenPrefix() + ", ownerType=ADMIN");
            return new ApiTokenSecretResponse(rawToken, response);
        });
    }

    private void lockDataSources(long... ids) {
        for (long dataSourceId : java.util.Arrays.stream(ids).distinct().sorted().toArray()) {
            dataSourceRepository.findByIdForUpdate(dataSourceId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        }
    }

    private ApiTokenRecord require(long id) {
        return repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
    }

    private TokenConfig validateConfig(ApiTokenRequest request, ApiTokenRecord existing) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求体不能为空");
        }
        String name = requireText(request.name(), "Token 名称不能为空", 128);
        if (request.dataSourceId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择数据源");
        }
        DataSourceRecord dataSource = dataSourceRepository.findById(request.dataSourceId())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        if (!dataSource.enabled()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DATASOURCE_DISABLED", "数据源已停用");
        }
        String inputPluginCode = request.inputPluginCode() == null || request.inputPluginCode().isBlank()
            ? "json"
            : requireText(request.inputPluginCode(), "输入插件不能为空", 64);
        pluginRegistry.require(inputPluginCode);
        List<DataOperation> operations = normalizeOperations(request.allowedOperations());
        List<TableIdentity> tables = normalizeTables(request.allowedTables());
        boolean allowTableInfo = Boolean.TRUE.equals(request.allowTableInfo());
        pluginRegistry.requireSupportsOperations(inputPluginCode, operations);
        validateAdminCapabilities(operations, allowTableInfo, dataSource);
        boolean enabled = request.enabled() == null
            ? (existing == null || existing.enabled())
            : request.enabled();
        Instant expiresAt = validateExpires(request.expiresAt());
        return new TokenConfig(name, dataSource.id(), inputPluginCode, tables, operations,
            allowTableInfo, enabled, expiresAt);
    }

    private TokenConfig validateExisting(ApiTokenRecord existing) {
        DataSourceRecord dataSource = dataSourceRepository.findById(existing.dataSourceId())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        if (!dataSource.enabled()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DATASOURCE_DISABLED", "数据源已停用");
        }
        InputPluginDescriptor descriptor = pluginRegistry.require(existing.inputPluginCode()).descriptor();
        List<DataOperation> operations = normalizeOperations(codec.readOperations(existing.allowedOperationsJson()));
        List<TableIdentity> tables = normalizeTables(codec.readTables(existing.allowedTablesJson()));
        for (DataOperation operation : operations) {
            if (!descriptor.operations().contains(operation)) {
                throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "PLUGIN_OPERATION_UNSUPPORTED",
                    "输入插件不支持授权操作: " + operation);
            }
        }
        validateAdminCapabilities(operations, existing.allowTableInfo(), dataSource);
        return new TokenConfig(
            existing.name(),
            existing.dataSourceId(),
            existing.inputPluginCode(),
            tables,
            operations,
            existing.allowTableInfo(),
            existing.enabled(),
            existing.expiresAt());
    }

    private void validateAdminCapabilities(
        List<DataOperation> operations,
        boolean allowTableInfo,
        DataSourceRecord dataSource
    ) {
        if (operations.isEmpty() && !allowTableInfo) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Token 至少需要一项能力：CRUD 操作或 table-info");
        }
        if (!dataSource.allowedOperations().containsAll(operations)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Token 操作超出数据源当前允许范围");
        }
        if (allowTableInfo && !dataSource.allowTableInfo()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "数据源未允许查看表结构");
        }
    }

    private List<TableIdentity> normalizeTables(List<TableIdentity> rawTables) {
        if (rawTables == null || rawTables.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "至少授权一张表");
        }
        Set<TableIdentity> unique = new LinkedHashSet<>();
        for (TableIdentity table : rawTables) {
            if (table == null || table.table() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许表必须包含 table");
            }
            if (table.catalog() != null && table.catalog().length() > 255
                || table.schema() != null && table.schema().length() > 255
                || table.table().length() > 255) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许表标识长度超过上限");
            }
            unique.add(table);
        }
        return List.copyOf(unique);
    }

    private static List<DataOperation> normalizeOperations(List<DataOperation> rawOperations) {
        if (rawOperations == null || rawOperations.isEmpty()) {
            return List.of();
        }
        Set<DataOperation> unique = new LinkedHashSet<>();
        for (DataOperation operation : rawOperations) {
            if (operation == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许操作不能为空");
            }
            unique.add(operation);
        }
        return new ArrayList<>(unique);
    }

    private Instant validateExpires(Instant expiresAt) {
        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "过期时间必须晚于当前时间");
        }
        return expiresAt;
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
}
