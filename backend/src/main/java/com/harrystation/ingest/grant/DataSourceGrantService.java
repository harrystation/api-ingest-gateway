package com.harrystation.ingest.grant;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.token.ApiTokenCodec;
import com.harrystation.ingest.token.ApiTokenRepository;
import com.harrystation.ingest.token.TableIdentity;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DataSourceGrantService {

    private record GrantConfig(
        List<TableIdentity> requestedTables,
        List<DataOperation> allowedOperations,
        boolean allowTableInfo
    ) {
    }

    private final DataSourceGrantRepository repository;
    private final DataSourceRepository dataSourceRepository;
    private final UserRepository userRepository;
    private final GrantTableValidator tableValidator;
    private final ApiTokenCodec codec;
    private final TransactionTemplate transactionTemplate;
    private final AdminAuditService auditService;
    private final ApiTokenRepository tokenRepository;

    public DataSourceGrantService(
        DataSourceGrantRepository repository,
        DataSourceRepository dataSourceRepository,
        UserRepository userRepository,
        GrantTableValidator tableValidator,
        ApiTokenCodec codec,
        TransactionTemplate transactionTemplate,
        AdminAuditService auditService,
        ApiTokenRepository tokenRepository
    ) {
        this.repository = repository;
        this.dataSourceRepository = dataSourceRepository;
        this.userRepository = userRepository;
        this.tableValidator = tableValidator;
        this.codec = codec;
        this.transactionTemplate = transactionTemplate;
        this.auditService = auditService;
        this.tokenRepository = tokenRepository;
    }

    public PageResponse<DataSourceGrantResponse> page(
        long userId,
        String status,
        int page,
        int pageSize,
        String sort,
        String direction
    ) {
        UserRecord user = requireUser(userId);
        String safeStatus = normalizeStatus(status);
        PageResponse<DataSourceGrantRecord> result = repository.page(
            userId, safeStatus, page, pageSize, sort, direction);
        return PageResponse.of(
            result.items().stream().map(grant -> toResponse(grant, user, requireDataSource(grant.dataSourceId()))).toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public DataSourceGrantResponse get(long id) {
        DataSourceGrantRecord grant = requireGrant(id);
        return toResponse(grant, requireUser(grant.userId()), requireDataSource(grant.dataSourceId()));
    }

    public DataSourceGrantResponse create(long userId, DataSourceGrantCreateRequest request) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求体不能为空");
        }
        if (request.dataSourceId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择数据源");
        }
        UserRecord user = requireUser(userId);
        requireTargetUser(user);
        DataSourceRecord dataSourceSnapshot = requireEnabledDataSource(request.dataSourceId());
        GrantConfig config = validateCreateConfig(
            request.allowedTables(),
            request.allowedOperations(),
            request.allowTableInfo(),
            dataSourceSnapshot);
        if (repository.findCurrentGrantId(userId, dataSourceSnapshot.id()).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "该用户在此数据源已有当前授权");
        }

        List<TableIdentity> normalizedTables = tableValidator.resolveAndNormalize(
            dataSourceSnapshot, config.requestedTables());
        try {
            return transactionTemplate.execute(status -> {
                DataSourceRecord dataSource = dataSourceRepository.findByIdForUpdate(dataSourceSnapshot.id())
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
                if (dataSource.version() != dataSourceSnapshot.version()) {
                    throw new ApiException(
                        HttpStatus.CONFLICT,
                        "VERSION_CONFLICT",
                        "数据源配置已变化，请刷新后重试");
                }
                requireDataSourceEnabled(dataSource);
                UserRecord lockedUser = userRepository.findByIdForUpdate(userId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
                requireTargetUser(lockedUser);
                if (repository.findCurrentGrantIdForUpdate(userId, dataSource.id()).isPresent()) {
                    throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "该用户在此数据源已有当前授权");
                }

                long id = repository.insert(new DataSourceGrantRecord(
                    -1L,
                    userId,
                    dataSource.id(),
                    codec.writeTables(normalizedTables),
                    codec.writeOperations(config.allowedOperations()),
                    config.allowTableInfo(),
                    0L,
                    null,
                    null,
                    null));
                repository.insertCurrent(userId, dataSource.id(), id);
                DataSourceGrantRecord created = requireGrant(id);
                DataSourceGrantResponse response = toResponse(created, lockedUser, dataSource);
                auditService.recordSuccess(
                    "DATA_SOURCE_GRANT_CREATE",
                    "data_source_grant",
                    Long.toString(id),
                    grantSummary(created, normalizedTables.size(), 0));
                return response;
            });
        } catch (DuplicateKeyException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_EXISTS", "该用户在此数据源已有当前授权");
        }
    }

    public DataSourceGrantResponse update(long id, DataSourceGrantUpdateRequest request) {
        if (request == null || request.version() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "编辑授权必须提供 version");
        }
        DataSourceGrantRecord existing = requireGrant(id);
        if (existing.revoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "GRANT_REVOKED", "授权已撤销，不能编辑");
        }
        if (existing.version() != request.version()) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已被其他操作修改，请刷新后重试");
        }
        requireCurrentGrant(existing);
        DataSourceRecord dataSourceSnapshot = requireEnabledDataSource(existing.dataSourceId());
        if (request.allowedTables() == null || request.allowedTables().isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "至少授权一张表");
        }
        List<TableIdentity> normalizedTables = tableValidator.resolveAndNormalize(
            dataSourceSnapshot, request.allowedTables());

        return transactionTemplate.execute(status -> {
            DataSourceRecord dataSource = dataSourceRepository.findByIdForUpdate(dataSourceSnapshot.id())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
            if (dataSource.version() != dataSourceSnapshot.version()) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "VERSION_CONFLICT",
                    "数据源配置已变化，请刷新后重试");
            }
            requireDataSourceEnabled(dataSource);
            UserRecord user = userRepository.findByIdForUpdate(existing.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
            Long currentGrantId = repository.findCurrentGrantIdForUpdate(existing.userId(), existing.dataSourceId())
                .orElse(null);
            DataSourceGrantRecord locked = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "授权不存在"));
            if (locked.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "GRANT_REVOKED", "授权已撤销，不能编辑");
            }
            if (currentGrantId == null || currentGrantId != id) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已不是当前有效授权");
            }
            if (locked.version() != request.version()) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已被其他操作修改，请刷新后重试");
            }
            List<DataOperation> mergedOperations = request.allowedOperations() == null
                ? codec.readOperations(locked.allowedOperationsJson())
                : normalizeOperations(request.allowedOperations());
            boolean mergedAllowTableInfo = request.allowTableInfo() == null
                ? locked.allowTableInfo()
                : request.allowTableInfo();
            validateCapabilities(mergedOperations, mergedAllowTableInfo, dataSource);
            int updated = repository.update(
                id,
                codec.writeTables(normalizedTables),
                codec.writeOperations(mergedOperations),
                mergedAllowTableInfo,
                request.version());
            if (updated == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已被其他操作修改，请刷新后重试");
            }
            int userTokensRevoked = tokenRepository.revokeUserTokensByGrant(id);
            DataSourceGrantRecord fresh = requireGrant(id);
            DataSourceGrantResponse response = toResponse(fresh, user, dataSource, userTokensRevoked);
            auditService.recordSuccess(
                "DATA_SOURCE_GRANT_UPDATE",
                "data_source_grant",
                Long.toString(id),
                grantSummary(fresh, normalizedTables.size(), userTokensRevoked));
            return response;
        });
    }

    public DataSourceGrantResponse revoke(long id, DataSourceGrantRevokeRequest request) {
        if (request == null || request.version() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "撤销授权必须提供 version");
        }
        DataSourceGrantRecord existing = requireGrant(id);
        if (existing.revoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "GRANT_REVOKED", "授权已撤销，不能重复撤销");
        }
        if (existing.version() != request.version()) {
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已被其他操作修改，请刷新后重试");
        }
        requireCurrentGrant(existing);

        return transactionTemplate.execute(status -> {
            UserRecord user = userRepository.findByIdForUpdate(existing.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
            Long currentGrantId = repository.findCurrentGrantIdForUpdate(existing.userId(), existing.dataSourceId())
                .orElse(null);
            DataSourceGrantRecord locked = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "授权不存在"));
            if (locked.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "GRANT_REVOKED", "授权已撤销，不能重复撤销");
            }
            if (currentGrantId == null || currentGrantId != id) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已不是当前有效授权");
            }
            if (locked.version() != request.version()) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已被其他操作修改，请刷新后重试");
            }
            if (repository.revoke(id, request.version()) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已被其他操作修改，请刷新后重试");
            }
            if (repository.deleteCurrent(existing.userId(), existing.dataSourceId(), id) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权当前指针已变化，请刷新后重试");
            }
            int userTokensRevoked = tokenRepository.revokeUserTokensByGrant(id);
            DataSourceGrantRecord fresh = requireGrant(id);
            DataSourceRecord dataSource = requireDataSource(fresh.dataSourceId());
            DataSourceGrantResponse response = toResponse(fresh, user, dataSource, userTokensRevoked);
            auditService.recordSuccess(
                "DATA_SOURCE_GRANT_REVOKE",
                "data_source_grant",
                Long.toString(id),
                grantSummary(fresh, codec.readTables(fresh.allowedTablesJson()).size(), userTokensRevoked));
            return response;
        });
    }

    private GrantConfig validateCreateConfig(
        List<TableIdentity> allowedTables,
        List<DataOperation> rawOperations,
        Boolean rawAllowTableInfo,
        DataSourceRecord dataSource
    ) {
        if (allowedTables == null || allowedTables.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "至少授权一张表");
        }
        List<DataOperation> operations = normalizeOperations(rawOperations);
        boolean allowTableInfo = Boolean.TRUE.equals(rawAllowTableInfo);
        validateCapabilities(operations, allowTableInfo, dataSource);
        return new GrantConfig(allowedTables, operations, allowTableInfo);
    }

    private static void validateCapabilities(
        List<DataOperation> operations,
        boolean allowTableInfo,
        DataSourceRecord dataSource
    ) {
        if (operations.isEmpty() && !allowTableInfo) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "授权至少需要一项能力：CRUD 操作或 table-info");
        }
        if (!dataSource.allowedOperations().containsAll(operations)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "授权操作超出数据源当前允许范围");
        }
        if (allowTableInfo && !dataSource.allowTableInfo()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "数据源未允许查看表结构");
        }
    }

    private static List<DataOperation> normalizeOperations(List<DataOperation> rawOperations) {
        if (rawOperations == null) {
            return List.of();
        }
        Set<DataOperation> unique = new LinkedHashSet<>();
        for (DataOperation operation : rawOperations) {
            if (operation == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许操作不能为空");
            }
            if (!unique.add(operation)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许操作不能重复");
            }
        }
        return List.copyOf(unique);
    }

    private static String normalizeStatus(String status) {
        String normalized = status == null || status.isBlank() ? "active" : status.trim().toLowerCase();
        if (!"active".equals(normalized) && !"revoked".equals(normalized) && !"all".equals(normalized)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "status 只能是 active、revoked 或 all");
        }
        return normalized;
    }

    private DataSourceGrantResponse toResponse(
        DataSourceGrantRecord grant,
        UserRecord user,
        DataSourceRecord dataSource
    ) {
        return toResponse(grant, user, dataSource, 0);
    }

    private DataSourceGrantResponse toResponse(
        DataSourceGrantRecord grant,
        UserRecord user,
        DataSourceRecord dataSource,
        int userTokensRevoked
    ) {
        List<TableIdentity> tables = codec.readTables(grant.allowedTablesJson());
        List<DataOperation> operations = codec.readOperations(grant.allowedOperationsJson());
        boolean current = repository.findCurrentGrantId(grant.userId(), grant.dataSourceId())
            .map(currentId -> currentId == grant.id())
            .orElse(false);
        boolean active = !grant.revoked() && current && user.enabled() && dataSource.enabled();
        List<DataOperation> effective = new ArrayList<>();
        if (active) {
            for (DataOperation operation : operations) {
                if (dataSource.allowedOperations().contains(operation)) {
                    effective.add(operation);
                }
            }
        }
        return new DataSourceGrantResponse(
            Long.toString(grant.id()),
            Long.toString(user.id()),
            user.username(),
            Long.toString(dataSource.id()),
            dataSource.name(),
            dataSource.enabled(),
            tables,
            operations,
            grant.allowTableInfo(),
            effective,
            active && grant.allowTableInfo() && dataSource.allowTableInfo(),
            grant.version(),
            grant.revoked(),
            grant.revokedAt(),
            grant.createdAt(),
            grant.updatedAt(),
            userTokensRevoked);
    }

    private UserRecord requireUser(long userId) {
        return userRepository.findById(userId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "用户不存在"));
    }

    private static void requireTargetUser(UserRecord user) {
        if (!"USER".equalsIgnoreCase(user.role())) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "新建授权的目标用户必须是 USER");
        }
    }

    private DataSourceRecord requireDataSource(long dataSourceId) {
        return dataSourceRepository.findById(dataSourceId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
    }

    private DataSourceRecord requireEnabledDataSource(long dataSourceId) {
        DataSourceRecord dataSource = requireDataSource(dataSourceId);
        requireDataSourceEnabled(dataSource);
        return dataSource;
    }

    private static void requireDataSourceEnabled(DataSourceRecord dataSource) {
        if (!dataSource.enabled()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DATASOURCE_DISABLED", "数据源已停用");
        }
    }

    private DataSourceGrantRecord requireGrant(long id) {
        return repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "授权不存在"));
    }

    private void requireCurrentGrant(DataSourceGrantRecord grant) {
        Long current = repository.findCurrentGrantId(grant.userId(), grant.dataSourceId()).orElse(null);
        if (current == null || current != grant.id()) {
            if (grant.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "GRANT_REVOKED", "授权已撤销");
            }
            throw new ApiException(HttpStatus.CONFLICT, "VERSION_CONFLICT", "授权已不是当前有效授权");
        }
    }

    private static String grantSummary(DataSourceGrantRecord grant, int tableCount, int userTokensRevoked) {
        return "userId=" + grant.userId()
            + ", dataSourceId=" + grant.dataSourceId()
            + ", version=" + grant.version()
            + ", allowedOperations=" + grant.allowedOperationsJson()
            + ", allowTableInfo=" + grant.allowTableInfo()
            + ", tables=" + tableCount
            + ", userTokensRevoked=" + userTokensRevoked;
    }
}
