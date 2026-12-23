package com.harrystation.ingest.token;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.common.TokenUtil;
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

    public ApiTokenService(
        ApiTokenRepository repository,
        ApiTokenCodec codec,
        DataSourceRepository dataSourceRepository,
        InputPluginRegistry pluginRegistry,
        TransactionTemplate transactionTemplate,
        Clock clock,
        AdminAuditService auditService
    ) {
        this.repository = repository;
        this.codec = codec;
        this.dataSourceRepository = dataSourceRepository;
        this.pluginRegistry = pluginRegistry;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.auditService = auditService;
    }

    public List<ApiTokenResponse> list() {
        return repository.findAll().stream().map(this::toResponse).toList();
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
        return page(page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, null);
    }

    public PageResponse<ApiTokenResponse> page(int page, int pageSize, String sort, String direction,
        String name, Long dataSourceId, Boolean enabled, Boolean revoked, String filterStatus) {
        PageResponse<ApiTokenRecord> result = repository.page(
            page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, filterStatus);
        return PageResponse.of(
            result.items().stream().map(this::toResponse).toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public ApiTokenResponse get(long id) {
        return toResponse(require(id));
    }

    public ApiTokenSecretResponse create(ApiTokenRequest request) {
        TokenConfig config = validateConfig(request, null);
        return transactionTemplate.execute(status -> {
            String rawToken = newRawToken();
            long id = repository.insert(new ApiTokenRecord(
                null,
                config.name(),
                config.dataSourceId(),
                config.inputPluginCode(),
                TokenUtil.sha256Hex(rawToken),
                tokenPrefix(rawToken),
                codec.writeTables(config.allowedTables()),
                codec.writeOperations(config.allowedOperations()),
                config.enabled(),
                config.expiresAt(),
                null,
                null,
                null,
                null));
            ApiTokenResponse response = get(id);
            auditService.recordSuccess(
                "TOKEN_CREATE",
                "api_token",
                Long.toString(id),
                "name=" + response.name() + ", prefix=" + response.tokenPrefix());
            return new ApiTokenSecretResponse(rawToken, response);
        });
    }

    public ApiTokenResponse update(long id, ApiTokenRequest request) {
        return transactionTemplate.execute(status -> {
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
                existing.updatedAt());
            if (repository.update(updated) == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在");
            }
            ApiTokenResponse response = get(id);
            auditService.recordSuccess(
                "TOKEN_UPDATE",
                "api_token",
                Long.toString(id),
                "name=" + response.name() + ", prefix=" + response.tokenPrefix()
                    + ", enabled=" + response.enabled());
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
                if (!token.revoked()) throw new ApiException(HttpStatus.CONFLICT, "TOKEN_NOT_REVOKED", "请先撤销Token再删除");
                repository.archive(id);
                auditService.recordSuccess("TOKEN_DELETE", "api_token", Long.toString(id), "revoked token removed from list; history retained");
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
                "name=" + existing.name() + ", prefix=" + existing.tokenPrefix());
        });
    }

    public ApiTokenSecretResponse rotate(long id) {
        return transactionTemplate.execute(status -> {
            ApiTokenRecord existing = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
            if (existing.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能轮换");
            }
            if (existing.expiredAt(clock.instant())) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_EXPIRED", "Token 已过期，请创建新 Token");
            }
            TokenConfig config = validateExisting(existing);
            String rawToken = newRawToken();
            long newId = repository.insert(new ApiTokenRecord(
                null,
                existing.name(),
                existing.dataSourceId(),
                existing.inputPluginCode(),
                TokenUtil.sha256Hex(rawToken),
                tokenPrefix(rawToken),
                codec.writeTables(config.allowedTables()),
                codec.writeOperations(config.allowedOperations()),
                existing.enabled(),
                existing.expiresAt(),
                null,
                null,
                null,
                null));
            if (repository.revoke(id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 状态已发生变化");
            }
            ApiTokenResponse response = get(newId);
            auditService.recordSuccess(
                "TOKEN_ROTATE",
                "api_token",
                Long.toString(newId),
                "oldId=" + id + ", name=" + response.name()
                    + ", prefix=" + response.tokenPrefix());
            return new ApiTokenSecretResponse(rawToken, response);
        });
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
        pluginRegistry.requireSupportsOperations(inputPluginCode, operations);
        boolean enabled = request.enabled() == null
            ? (existing == null || existing.enabled())
            : request.enabled();
        Instant expiresAt = request.expiresAt();
        if (expiresAt != null && !expiresAt.isAfter(clock.instant())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "过期时间必须晚于当前时间");
        }
        return new TokenConfig(name, dataSource.id(), inputPluginCode, tables, operations, enabled, expiresAt);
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
        return new TokenConfig(
            existing.name(),
            existing.dataSourceId(),
            existing.inputPluginCode(),
            tables,
            operations,
            existing.enabled(),
            existing.expiresAt());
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
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许操作不能为空");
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

    private ApiTokenResponse toResponse(ApiTokenRecord record) {
        Instant now = clock.instant();
        return new ApiTokenResponse(
            Long.toString(record.id()),
            record.name(),
            Long.toString(record.dataSourceId()),
            record.inputPluginCode(),
            codec.readTables(record.allowedTablesJson()),
            codec.readOperations(record.allowedOperationsJson()),
            record.tokenPrefix(),
            record.enabled(),
            record.revokedAt() != null,
            record.expiredAt(now),
            record.expiresAt(),
            record.revokedAt(),
            record.lastUsedAt(),
            record.createdAt(),
            record.updatedAt());
    }

    private static String newRawToken() {
        return "igt_" + TokenUtil.randomToken(32);
    }

    private static String tokenPrefix(String rawToken) {
        return rawToken.substring(0, Math.min(12, rawToken.length()));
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
