package com.harrystation.ingest.token;

import com.harrystation.ingest.audit.AdminAuditService;
import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.PageResponse;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.grant.DataSourceGrantRecord;
import com.harrystation.ingest.grant.DataSourceGrantRepository;
import com.harrystation.ingest.grant.GrantTableValidator;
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
public class UserTokenService {

    private static final String FIXED_PLUGIN = "json";

    private record UserTokenPatch(
        String name,
        List<TableIdentity> allowedTables,
        List<DataOperation> allowedOperations,
        Boolean allowTableInfo,
        Boolean enabled,
        Instant expiresAt
    ) {
    }

    private record GrantContext(
        UserRecord user,
        DataSourceRecord dataSource,
        DataSourceGrantRecord grant,
        List<TableIdentity> grantTables,
        List<DataOperation> grantOperations
    ) {
    }

    private final ApiTokenRepository repository;
    private final ApiTokenCodec codec;
    private final ApiTokenSecrets secrets;
    private final ApiTokenResponseMapper responses;
    private final UserRepository userRepository;
    private final DataSourceRepository dataSourceRepository;
    private final DataSourceGrantRepository grantRepository;
    private final GrantTableValidator tableValidator;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;
    private final AdminAuditService auditService;

    public UserTokenService(
        ApiTokenRepository repository,
        ApiTokenCodec codec,
        ApiTokenSecrets secrets,
        ApiTokenResponseMapper responses,
        UserRepository userRepository,
        DataSourceRepository dataSourceRepository,
        DataSourceGrantRepository grantRepository,
        GrantTableValidator tableValidator,
        TransactionTemplate transactionTemplate,
        Clock clock,
        AdminAuditService auditService
    ) {
        this.repository = repository;
        this.codec = codec;
        this.secrets = secrets;
        this.responses = responses;
        this.userRepository = userRepository;
        this.dataSourceRepository = dataSourceRepository;
        this.grantRepository = grantRepository;
        this.tableValidator = tableValidator;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
        this.auditService = auditService;
    }

    public PageResponse<ApiTokenResponse> pageForUser(
        long userId,
        int page,
        int pageSize,
        String sort,
        String direction,
        String name,
        Long dataSourceId,
        String status
    ) {
        String safeStatus = status == null || status.isBlank() ? "active" : status.trim();
        PageResponse<ApiTokenRecord> result = repository.pageForUser(
            userId, page, pageSize, sort, direction, name, dataSourceId, null, null, safeStatus);
        return PageResponse.of(
            result.items().stream().map(responses::toResponse).toList(),
            result.total(),
            result.page(),
            result.pageSize());
    }

    public ApiTokenResponse getForUser(long userId, long id) {
        return responses.toResponse(requireUserToken(userId, id));
    }

    public ApiTokenSecretResponse createForUser(long userId, UserTokenCreateRequest request) {
        UserRecord user = requireSelfUser(userId);
        String name = requireText(request == null ? null : request.name(), "Token 名称不能为空", 128);
        if (request == null || request.dataSourceId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择数据源");
        }
        Instant expiresAt = validateExpires(request.expiresAt());
        boolean enabled = request.enabled() == null || request.enabled();
        DataSourceRecord dataSourceSnapshot = requireEnabledDataSource(request.dataSourceId());
        GrantContext grant = requireCurrentGrant(user.id(), dataSourceSnapshot);
        List<TableIdentity> tables = tableValidator.resolveAuthorizedAndNormalize(
            dataSourceSnapshot, grant.grantTables(), request.allowedTables(), false);
        List<DataOperation> operations = normalizeOperations(request.allowedOperations());
        boolean allowTableInfo = Boolean.TRUE.equals(request.allowTableInfo());
        validateUserCapabilities(operations, allowTableInfo, grant, dataSourceSnapshot);

        return transactionTemplate.execute(status -> {
            DataSourceRecord dataSource = dataSourceRepository.findByIdForUpdate(dataSourceSnapshot.id())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
            if (dataSource.version() != dataSourceSnapshot.version()) {
                throw tokenConfigChanged();
            }
            requireEnabledDataSource(dataSource);
            UserRecord lockedUser = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户不可用"));
            if (!lockedUser.enabled() || !"USER".equalsIgnoreCase(lockedUser.role())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户不可用");
            }
            Long currentGrantId = grantRepository.findCurrentGrantIdForUpdate(userId, dataSource.id()).orElse(null);
            if (currentGrantId == null || currentGrantId != grant.grant().id()) {
                throw tokenConfigChanged();
            }
            DataSourceGrantRecord lockedGrant = grantRepository.findByIdForUpdate(currentGrantId)
                .orElseThrow(UserTokenService::tokenConfigChanged);
            validateCurrentGrant(lockedGrant, grant, dataSource);
            List<TableIdentity> lockedGrantTables = codec.readTables(lockedGrant.allowedTablesJson());
            if (!new LinkedHashSet<>(lockedGrantTables).containsAll(tables)) {
                throw tokenConfigChanged();
            }
            validateUserCapabilities(operations, allowTableInfo, lockedGrant, dataSource);

            String rawToken = secrets.newRawToken();
            long id = repository.insert(new ApiTokenRecord(
                null,
                name,
                dataSource.id(),
                FIXED_PLUGIN,
                secrets.hash(rawToken),
                secrets.tokenPrefix(rawToken),
                codec.writeTables(tables),
                codec.writeOperations(operations),
                enabled,
                expiresAt,
                null,
                null,
                null,
                null,
                "USER",
                userId,
                lockedGrant.id(),
                lockedGrant.version(),
                allowTableInfo));
            ApiTokenResponse response = responses.toResponse(requireRecord(id));
            auditService.recordSuccess(
                "TOKEN_CREATE",
                "api_token",
                Long.toString(id),
                tokenSummary(response));
            return new ApiTokenSecretResponse(rawToken, response);
        });
    }

    public ApiTokenResponse updateForUser(long userId, long id, UserTokenUpdateRequest request) {
        requireSelfUser(userId);
        ApiTokenRecord existing = repository.findByIdForUser(userId, id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
        return updateInternal(existing, patch(request), userId);
    }

    /**
     * ADMIN can edit a USER-owned token's mutable configuration, but cannot
     * change its owner, grant, dataSource or fixed input plugin.
     */
    public ApiTokenResponse updateAsAdmin(long id, ApiTokenRequest request) {
        ApiTokenRecord existing = repository.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在"));
        if (!existing.isUserOwned()) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_OWNER_MISMATCH", "不是用户归属 Token");
        }
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求体不能为空");
        }
        if (request.dataSourceId() != null && request.dataSourceId() != existing.dataSourceId()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "用户 Token 不能修改数据源");
        }
        if (request.inputPluginCode() != null && !request.inputPluginCode().isBlank()
            && !request.inputPluginCode().equals(existing.inputPluginCode())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "用户 Token 输入插件不可修改");
        }
        return updateInternal(existing, new UserTokenPatch(
            request.name(),
            request.allowedTables(),
            request.allowedOperations(),
            request.allowTableInfo(),
            request.enabled(),
            request.expiresAt()), null);
    }

    private ApiTokenResponse updateInternal(
        ApiTokenRecord existing,
        UserTokenPatch patch,
        Long selfUserId
    ) {
        if (existing.revoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能修改");
        }
        if (!existing.isUserOwned() || existing.ownerUserId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_OWNER_MISMATCH", "不是用户归属 Token");
        }
        if (selfUserId != null && !java.util.Objects.equals(existing.ownerUserId(), selfUserId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在");
        }
        UserRecord owner = requireOwnerUser(existing.ownerUserId());
        DataSourceRecord dataSourceSnapshot = requireEnabledDataSource(existing.dataSourceId());
        GrantContext grant = requireCurrentGrant(owner.id(), dataSourceSnapshot);
        if (grant.grant().id() != existing.grantId()
            || existing.grantVersion() == null
            || grant.grant().version() != existing.grantVersion()) {
            throw tokenConfigChanged();
        }
        String name = patch.name() == null
            ? existing.name()
            : requireText(patch.name(), "Token 名称不能为空", 128);
        List<TableIdentity> tables = patch.allowedTables() == null
            ? codec.readTables(existing.allowedTablesJson())
            : tableValidator.resolveAuthorizedAndNormalize(
                dataSourceSnapshot, grant.grantTables(), patch.allowedTables(), false);
        List<DataOperation> operations = patch.allowedOperations() == null
            ? codec.readOperations(existing.allowedOperationsJson())
            : normalizeOperations(patch.allowedOperations());
        boolean allowTableInfo = patch.allowTableInfo() == null
            ? existing.allowTableInfo()
            : patch.allowTableInfo();
        boolean enabled = patch.enabled() == null ? existing.enabled() : patch.enabled();
        Instant expiresAt = validateExpires(patch.expiresAt());
        validateUserCapabilities(operations, allowTableInfo, grant, dataSourceSnapshot);

        return transactionTemplate.execute(status -> {
            DataSourceRecord dataSource = dataSourceRepository.findByIdForUpdate(dataSourceSnapshot.id())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
            if (dataSource.version() != dataSourceSnapshot.version()) {
                throw tokenConfigChanged();
            }
            requireEnabledDataSource(dataSource);
            UserRecord lockedOwner = userRepository.findByIdForUpdate(owner.id())
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 归属用户不可用"));
            if (!lockedOwner.enabled()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 归属用户不可用");
            }
            Long currentGrantId = grantRepository.findCurrentGrantIdForUpdate(owner.id(), dataSource.id()).orElse(null);
            if (currentGrantId == null || currentGrantId != grant.grant().id()) {
                throw tokenConfigChanged();
            }
            DataSourceGrantRecord lockedGrant = grantRepository.findByIdForUpdate(currentGrantId)
                .orElseThrow(UserTokenService::tokenConfigChanged);
            validateCurrentGrant(lockedGrant, grant, dataSource);
            List<TableIdentity> lockedGrantTables = codec.readTables(lockedGrant.allowedTablesJson());
            if (!new LinkedHashSet<>(lockedGrantTables).containsAll(tables)) {
                throw tokenConfigChanged();
            }
            ApiTokenRecord lockedToken = selfUserId == null
                ? repository.findByIdForUpdate(existing.id()).orElseThrow(UserTokenService::tokenNotFound)
                : repository.findByIdForUpdateForUser(selfUserId, existing.id())
                    .orElseThrow(UserTokenService::tokenNotFound);
            if (lockedToken.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能修改");
            }
            if (!sameOwnership(lockedToken, existing) || !sameConfiguration(lockedToken, existing)) {
                throw tokenConfigChanged();
            }
            validateUserCapabilities(operations, allowTableInfo, lockedGrant, dataSource);
            ApiTokenRecord updated = new ApiTokenRecord(
                lockedToken.id(),
                name,
                lockedToken.dataSourceId(),
                lockedToken.inputPluginCode(),
                lockedToken.tokenHash(),
                lockedToken.tokenPrefix(),
                codec.writeTables(tables),
                codec.writeOperations(operations),
                enabled,
                expiresAt,
                lockedToken.revokedAt(),
                lockedToken.lastUsedAt(),
                lockedToken.createdAt(),
                lockedToken.updatedAt(),
                lockedToken.ownerType(),
                lockedToken.ownerUserId(),
                lockedToken.grantId(),
                lockedToken.grantVersion(),
                allowTableInfo);
            if (repository.update(updated) == 0) {
                throw tokenNotFound();
            }
            ApiTokenResponse response = responses.toResponse(requireRecord(existing.id()));
            auditService.recordSuccess(
                "TOKEN_UPDATE",
                "api_token",
                Long.toString(existing.id()),
                tokenSummary(response) + ", enabled=" + response.enabled());
            return response;
        });
    }

    public ApiTokenSecretResponse rotateForUser(long userId, long id) {
        requireSelfUser(userId);
        ApiTokenRecord existing = repository.findByIdForUser(userId, id)
            .orElseThrow(UserTokenService::tokenNotFound);
        return rotateInternal(existing, userId);
    }

    public ApiTokenSecretResponse rotateAsAdmin(long id) {
        ApiTokenRecord existing = repository.findById(id)
            .orElseThrow(UserTokenService::tokenNotFound);
        if (!existing.isUserOwned()) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_OWNER_MISMATCH", "不是用户归属 Token");
        }
        return rotateInternal(existing, null);
    }

    private ApiTokenSecretResponse rotateInternal(ApiTokenRecord existing, Long selfUserId) {
        if (existing.revoked()) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能轮换");
        }
        if (existing.expiredAt(clock.instant())) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_EXPIRED", "Token 已过期，请创建新 Token");
        }
        if (!existing.isUserOwned() || existing.ownerUserId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "TOKEN_OWNER_MISMATCH", "不是用户归属 Token");
        }
        if (selfUserId != null && !java.util.Objects.equals(existing.ownerUserId(), selfUserId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在");
        }
        requireOwnerUser(existing.ownerUserId());
        DataSourceRecord dataSourceSnapshot = requireEnabledDataSource(existing.dataSourceId());
        GrantContext grant = requireCurrentGrant(existing.ownerUserId(), dataSourceSnapshot);
        if (grant.grant().id() != existing.grantId()
            || existing.grantVersion() == null
            || grant.grant().version() != existing.grantVersion()) {
            throw tokenConfigChanged();
        }
        List<TableIdentity> tables = codec.readTables(existing.allowedTablesJson());
        List<DataOperation> operations = codec.readOperations(existing.allowedOperationsJson());
        if (!new LinkedHashSet<>(grant.grantTables()).containsAll(tables)) {
            throw tokenConfigChanged();
        }
        validateUserCapabilities(operations, existing.allowTableInfo(), grant, dataSourceSnapshot);

        return transactionTemplate.execute(status -> {
            DataSourceRecord dataSource = dataSourceRepository.findByIdForUpdate(dataSourceSnapshot.id())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
            if (dataSource.version() != dataSourceSnapshot.version()) {
                throw tokenConfigChanged();
            }
            requireEnabledDataSource(dataSource);
            UserRecord owner = userRepository.findByIdForUpdate(existing.ownerUserId())
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 归属用户不可用"));
            if (!owner.enabled()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 归属用户不可用");
            }
            Long currentGrantId = grantRepository.findCurrentGrantIdForUpdate(owner.id(), dataSource.id())
                .orElse(null);
            if (currentGrantId == null || currentGrantId != grant.grant().id()) {
                throw tokenConfigChanged();
            }
            DataSourceGrantRecord lockedGrant = grantRepository.findByIdForUpdate(currentGrantId)
                .orElseThrow(UserTokenService::tokenConfigChanged);
            validateCurrentGrant(lockedGrant, grant, dataSource);
            ApiTokenRecord lockedToken = selfUserId == null
                ? repository.findByIdForUpdate(existing.id()).orElseThrow(UserTokenService::tokenNotFound)
                : repository.findByIdForUpdateForUser(selfUserId, existing.id())
                    .orElseThrow(UserTokenService::tokenNotFound);
            if (lockedToken.revoked()) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 已撤销，不能轮换");
            }
            if (!sameOwnership(lockedToken, existing) || !sameConfiguration(lockedToken, existing)) {
                throw tokenConfigChanged();
            }
            validateUserCapabilities(operations, existing.allowTableInfo(), lockedGrant, dataSource);
            if (lockedToken.expiredAt(clock.instant())) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_EXPIRED", "Token已过期");
            }
            String rawToken = secrets.newRawToken();
            long newId = repository.insert(new ApiTokenRecord(
                null,
                existing.name(),
                existing.dataSourceId(),
                existing.inputPluginCode(),
                secrets.hash(rawToken),
                secrets.tokenPrefix(rawToken),
                codec.writeTables(tables),
                codec.writeOperations(operations),
                existing.enabled(),
                existing.expiresAt(),
                null,
                null,
                null,
                null,
                "USER",
                existing.ownerUserId(),
                existing.grantId(),
                existing.grantVersion(),
                existing.allowTableInfo()));
            if (repository.revoke(lockedToken.id()) == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "TOKEN_REVOKED", "Token 状态已发生变化");
            }
            ApiTokenResponse response = responses.toResponse(requireRecord(newId));
            auditService.recordSuccess(
                "TOKEN_ROTATE",
                "api_token",
                Long.toString(newId),
                "oldId=" + existing.id() + ", " + tokenSummary(response));
            return new ApiTokenSecretResponse(rawToken, response);
        });
    }

    public void revokeForUser(long userId, long id) {
        transactionTemplate.executeWithoutResult(status -> {
            ApiTokenRecord existing = repository.findByIdForUpdateForUser(userId, id)
                .orElseThrow(UserTokenService::tokenNotFound);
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

    public void archiveForUser(long userId, List<Long> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请选择1至100个已撤销Token");
        }
        List<Long> ordered = ids.stream().distinct().sorted().toList();
        transactionTemplate.executeWithoutResult(status -> {
            for (long id : ordered) {
                ApiTokenRecord token = repository.findByIdForUpdateForUser(userId, id)
                    .orElseThrow(UserTokenService::tokenNotFound);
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

    private UserTokenPatch patch(UserTokenUpdateRequest request) {
        if (request == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "请求体不能为空");
        }
        return new UserTokenPatch(
            request.name(),
            request.allowedTables(),
            request.allowedOperations(),
            request.allowTableInfo(),
            request.enabled(),
            request.expiresAt());
    }

    private UserRecord requireSelfUser(long userId) {
        UserRecord user = userRepository.findById(userId)
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已失效"));
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已失效");
        }
        if (!"USER".equalsIgnoreCase(user.role())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "仅普通用户可访问");
        }
        return user;
    }

    private UserRecord requireOwnerUser(long userId) {
        UserRecord user = userRepository.findById(userId)
            .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 归属用户不可用"));
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 归属用户不可用");
        }
        return user;
    }

    private DataSourceRecord requireEnabledDataSource(long dataSourceId) {
        DataSourceRecord dataSource = dataSourceRepository.findById(dataSourceId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        requireEnabledDataSource(dataSource);
        return dataSource;
    }

    private static void requireEnabledDataSource(DataSourceRecord dataSource) {
        if (!dataSource.enabled()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DATASOURCE_DISABLED", "数据源已停用");
        }
    }

    private GrantContext requireCurrentGrant(long userId, DataSourceRecord dataSource) {
        Long currentGrantId = grantRepository.findCurrentGrantId(userId, dataSource.id()).orElse(null);
        if (currentGrantId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户没有该数据源的有效授权");
        }
        DataSourceGrantRecord grant = grantRepository.findById(currentGrantId)
            .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户没有该数据源的有效授权"));
        if (grant.revoked() || grant.userId() != userId || grant.dataSourceId() != dataSource.id()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户没有该数据源的有效授权");
        }
        return new GrantContext(
            requireOwnerUser(userId),
            dataSource,
            grant,
            codec.readTables(grant.allowedTablesJson()),
            codec.readOperations(grant.allowedOperationsJson()));
    }

    private void validateCurrentGrant(
        DataSourceGrantRecord lockedGrant,
        GrantContext snapshot,
        DataSourceRecord dataSource
    ) {
        if (lockedGrant.revoked()
            || lockedGrant.version() != snapshot.grant().version()
            || lockedGrant.userId() != snapshot.user().id()
            || lockedGrant.dataSourceId() != dataSource.id()) {
            throw tokenConfigChanged();
        }
    }

    private void validateUserCapabilities(
        List<DataOperation> operations,
        boolean allowTableInfo,
        GrantContext grant,
        DataSourceRecord dataSource
    ) {
        validateUserCapabilities(operations, allowTableInfo, grant.grant(), dataSource);
    }

    private void validateUserCapabilities(
        List<DataOperation> operations,
        boolean allowTableInfo,
        DataSourceGrantRecord grant,
        DataSourceRecord dataSource
    ) {
        if (operations.isEmpty() && !allowTableInfo) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Token 至少需要一项能力：CRUD 操作或 table-info");
        }
        List<DataOperation> grantOperations = codec.readOperations(grant.allowedOperationsJson());
        if (!grantOperations.containsAll(operations) || !dataSource.allowedOperations().containsAll(operations)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 操作超出当前授权或数据源上限");
        }
        if (allowTableInfo && (!grant.allowTableInfo() || !dataSource.allowTableInfo())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Token 的 table-info 超出当前授权或数据源上限");
        }
    }

    private ApiTokenRecord requireUserToken(long userId, long id) {
        return repository.findByIdForUser(userId, id)
            .orElseThrow(UserTokenService::tokenNotFound);
    }

    private ApiTokenRecord requireRecord(long id) {
        return repository.findById(id).orElseThrow(UserTokenService::tokenNotFound);
    }

    private static boolean sameConfiguration(ApiTokenRecord current, ApiTokenRecord snapshot) {
        return java.util.Objects.equals(current.name(), snapshot.name())
            && java.util.Objects.equals(current.allowedTablesJson(), snapshot.allowedTablesJson())
            && java.util.Objects.equals(current.allowedOperationsJson(), snapshot.allowedOperationsJson())
            && java.util.Objects.equals(current.expiresAt(), snapshot.expiresAt())
            && current.enabled() == snapshot.enabled()
            && current.allowTableInfo() == snapshot.allowTableInfo();
    }
    private static boolean sameOwnership(ApiTokenRecord current, ApiTokenRecord snapshot) {
        return java.util.Objects.equals(current.ownerType(), snapshot.ownerType())
            && java.util.Objects.equals(current.ownerUserId(), snapshot.ownerUserId())
            && java.util.Objects.equals(current.grantId(), snapshot.grantId())
            && java.util.Objects.equals(current.grantVersion(), snapshot.grantVersion())
            && current.dataSourceId() == snapshot.dataSourceId();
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

    private static ApiException tokenConfigChanged() {
        return new ApiException(HttpStatus.CONFLICT, "TOKEN_CONFIG_CHANGED", "授权或配置已变化，请刷新后重试");
    }

    private static ApiException tokenNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Token 不存在");
    }

    private static String tokenSummary(ApiTokenResponse response) {
        return "name=" + response.name()
            + ", prefix=" + response.tokenPrefix()
            + ", ownerType=" + response.ownerType()
            + ", ownerUserId=" + response.ownerUserId()
            + ", grantId=" + response.grantId()
            + ", grantVersion=" + response.grantVersion();
    }
}
