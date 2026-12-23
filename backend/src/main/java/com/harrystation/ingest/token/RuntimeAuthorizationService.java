package com.harrystation.ingest.token;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.grant.DataSourceGrantRecord;
import com.harrystation.ingest.grant.DataSourceGrantRepository;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Re-reads current token ownership, grant, user and data-source state for each
 * execution. No result is cached and no display response should be used as a
 * security decision. Unknown ownership or unreadable permission configuration
 * fails closed.
 */
@Service
public class RuntimeAuthorizationService {

    private final DataSourceRepository dataSourceRepository;
    private final DataSourceGrantRepository grantRepository;
    private final UserRepository userRepository;
    private final ApiTokenCodec codec;

    public RuntimeAuthorizationService(
        DataSourceRepository dataSourceRepository,
        DataSourceGrantRepository grantRepository,
        UserRepository userRepository,
        ApiTokenCodec codec
    ) {
        this.dataSourceRepository = dataSourceRepository;
        this.grantRepository = grantRepository;
        this.userRepository = userRepository;
        this.codec = codec;
    }

    public RuntimeTokenAuthorization authorize(AuthenticatedApiToken token) {
        ApiTokenRecord record = token.record();
        String ownerType = record.ownerType();
        UserRecord owner = null;
        DataSourceGrantRecord grant = null;
        List<TableIdentity> grantTables = null;
        List<DataOperation> grantOperations = null;
        if ("ADMIN".equalsIgnoreCase(ownerType)) {
            if (record.ownerUserId() != null || record.grantId() != null || record.grantVersion() != null) {
                throw unauthorized();
            }
        } else if ("USER".equalsIgnoreCase(ownerType)) {
            if (record.ownerUserId() == null || record.grantId() == null || record.grantVersion() == null) {
                throw unauthorized();
            }
            owner = userRepository.findById(record.ownerUserId()).orElseThrow(
                RuntimeAuthorizationService::unauthorized);
            if (!owner.enabled()) {
                throw unauthorized();
            }
            grant = grantRepository.findById(record.grantId()).orElseThrow(
                RuntimeAuthorizationService::unauthorized);
            if (grant.revoked()
                || grant.userId() != owner.id()
                || grant.dataSourceId() != record.dataSourceId()
                || grant.version() != record.grantVersion()) {
                throw unauthorized();
            }
            Long currentGrantId = grantRepository.findCurrentGrantId(owner.id(), record.dataSourceId())
                .orElse(null);
            if (currentGrantId == null || currentGrantId != grant.id()) {
                throw unauthorized();
            }
            try {
                grantTables = codec.readTables(grant.allowedTablesJson());
                grantOperations = codec.readOperations(grant.allowedOperationsJson());
            } catch (RuntimeException ex) {
                throw unauthorized();
            }
        } else {
            throw unauthorized();
        }

        DataSourceRecord dataSource = dataSourceRepository.findById(record.dataSourceId())
            .orElseThrow(RuntimeAuthorizationService::dataSourceUnavailable);
        if (!dataSource.enabled()) {
            throw dataSourceUnavailable();
        }

        List<DataOperation> effective = new ArrayList<>();
        for (DataOperation operation : token.allowedOperations()) {
            if (operation == null
                || !dataSource.allowedOperations().contains(operation)
                || !token.plugin().operations().contains(operation)
                || (grantOperations != null && !grantOperations.contains(operation))) {
                continue;
            }
            effective.add(operation);
        }
        boolean effectiveTableInfo = record.allowTableInfo()
            && dataSource.allowTableInfo()
            && (grant == null || grant.allowTableInfo());

        return new RuntimeTokenAuthorization(
            token,
            dataSource,
            owner,
            grant,
            token.allowedTables(),
            grantTables,
            effective,
            effectiveTableInfo);
    }

    public void requireOperation(RuntimeTokenAuthorization authorization, DataOperation operation) {
        if (operation == null || !authorization.effectiveOperations().contains(operation)) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "当前凭据未授权该操作");
        }
    }

    public void requireTableInformation(RuntimeTokenAuthorization authorization) {
        if (!authorization.effectiveAllowTableInfo()) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "当前凭据无权查看表结构");
        }
    }

    public void requireSelectForSample(RuntimeTokenAuthorization authorization) {
        if (!authorization.effectiveOperations().contains(DataOperation.SELECT)) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "当前凭据没有样本查询权限");
        }
    }

    private static ApiException unauthorized() {
        return new ApiException(
            HttpStatus.UNAUTHORIZED,
            "UNAUTHENTICATED",
            "机器 Token 无效、已过期、已撤销或归属/授权失效");
    }

    private static ApiException dataSourceUnavailable() {
        return new ApiException(
            HttpStatus.SERVICE_UNAVAILABLE,
            "DATASOURCE_UNAVAILABLE",
            "目标数据源不可用");
    }
}
