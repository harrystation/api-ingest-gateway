package com.harrystation.ingest.grant;

import com.harrystation.ingest.auth.UserRecord;
import com.harrystation.ingest.auth.UserRepository;
import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.data.PhysicalTableResolver;
import com.harrystation.ingest.data.ResolvedTable;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.datasource.DataSourceRepository;
import com.harrystation.ingest.metadata.ColumnListResponse;
import com.harrystation.ingest.metadata.TableListResponse;
import com.harrystation.ingest.metadata.TableMetadata;
import com.harrystation.ingest.token.ApiTokenCodec;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class UserDataSourceService {

    private record ActiveGrant(
        UserRecord user,
        DataSourceRecord dataSource,
        DataSourceGrantRecord grant,
        List<TableIdentity> tables,
        List<DataOperation> operations
    ) {
    }

    private final UserRepository userRepository;
    private final DataSourceRepository dataSourceRepository;
    private final DataSourceGrantRepository grantRepository;
    private final ApiTokenCodec codec;
    private final DataSourceRegistry dataSourceRegistry;
    private final PhysicalTableResolver physicalTableResolver;

    public UserDataSourceService(
        UserRepository userRepository,
        DataSourceRepository dataSourceRepository,
        DataSourceGrantRepository grantRepository,
        ApiTokenCodec codec,
        DataSourceRegistry dataSourceRegistry,
        PhysicalTableResolver physicalTableResolver
    ) {
        this.userRepository = userRepository;
        this.dataSourceRepository = dataSourceRepository;
        this.grantRepository = grantRepository;
        this.codec = codec;
        this.dataSourceRegistry = dataSourceRegistry;
        this.physicalTableResolver = physicalTableResolver;
    }

    public List<UserDataSourceResponse> listForUser(long userId) {
        requireEnabledUser(userId);
        List<UserDataSourceResponse> responses = new ArrayList<>();
        for (DataSourceGrantRecord grant : grantRepository.findActiveCurrentByUser(userId)) {
            DataSourceRecord dataSource = dataSourceRepository.findById(grant.dataSourceId()).orElse(null);
            if (dataSource == null || !dataSource.enabled()) {
                continue;
            }
            List<TableIdentity> tables = codec.readTables(grant.allowedTablesJson());
            List<DataOperation> operations = codec.readOperations(grant.allowedOperationsJson());
            responses.add(toResponse(dataSource, grant, tables, operations));
        }
        responses.sort(Comparator
            .comparing(UserDataSourceResponse::dataSourceName, Comparator.nullsLast(String::compareToIgnoreCase))
            .thenComparing(UserDataSourceResponse::dataSourceId));
        return responses;
    }

    public TableListResponse tables(long userId, long dataSourceId, String catalog, String schema) {
        ActiveGrant active = requireActiveGrant(userId, dataSourceId);
        List<TableIdentity> allowed = active.tables();
        List<TableMetadata> resolvedTables = new ArrayList<>();
        try (Connection connection = dataSourceRegistry.getConnection(dataSourceId)) {
            for (TableIdentity table : allowed) {
                try {
                    ResolvedTable resolved = physicalTableResolver.resolveAuthorized(
                        connection,
                        active.dataSource(),
                        allowed,
                        table,
                        "表不存在或无权访问",
                        false);
                    if (catalog != null && !catalog.equals(resolved.catalog())) {
                        continue;
                    }
                    if (schema != null && !schema.equals(resolved.schema())) {
                        continue;
                    }
                    resolvedTables.add(new TableMetadata(
                        resolved.catalog(), resolved.schema(), resolved.table(), resolved.type()));
                } catch (ApiException ex) {
                    if ("DATASOURCE_DISABLED".equals(ex.getCode())) {
                        throw new ApiException(
                            HttpStatus.UNPROCESSABLE_ENTITY,
                            "DATASOURCE_DISABLED",
                            "数据源已停用");
                    }
                    if ("FORBIDDEN".equals(ex.getCode())) {
                        // An allowed table that no longer exists is omitted; the
                        // user must never see tables outside the grant.
                        continue;
                    }
                    throw ex;
                }
            }
        } catch (SQLException ex) {
            throw JdbcErrors.metadataFailed(ex);
        }
        resolvedTables.sort(Comparator
            .comparing(TableMetadata::schema, Comparator.nullsFirst(String::compareTo))
            .thenComparing(TableMetadata::table, Comparator.nullsFirst(String::compareTo)));
        return new TableListResponse(List.copyOf(resolvedTables), false);
    }

    public ColumnListResponse columns(
        long userId,
        long dataSourceId,
        String catalog,
        String schema,
        String table
    ) {
        ActiveGrant active = requireActiveGrant(userId, dataSourceId);
        if (!active.grant().allowTableInfo() || !active.dataSource().allowTableInfo()) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "当前授权不允许查看表结构");
        }
        if (table == null || table.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "table 不能为空");
        }
        TableIdentity requested = new TableIdentity(catalog, schema, table);
        try (Connection connection = dataSourceRegistry.getConnection(dataSourceId)) {
            ResolvedTable resolved = physicalTableResolver.resolveAuthorized(
                connection,
                active.dataSource(),
                active.tables(),
                requested,
                "表不存在或无权访问",
                false);
            return new ColumnListResponse(resolved.columns());
        } catch (ApiException ex) {
            if ("DATASOURCE_DISABLED".equals(ex.getCode())) {
                throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "DATASOURCE_DISABLED",
                    "数据源已停用");
            }
            throw ex;
        } catch (SQLException ex) {
            throw JdbcErrors.metadataFailed(ex);
        }
    }

    private ActiveGrant requireActiveGrant(long userId, long dataSourceId) {
        UserRecord user = requireEnabledUser(userId);
        DataSourceRecord dataSource = dataSourceRepository.findById(dataSourceId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "数据源不存在"));
        if (!dataSource.enabled()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "DATASOURCE_DISABLED", "数据源已停用");
        }
        Long currentGrantId = grantRepository.findCurrentGrantId(userId, dataSourceId).orElse(null);
        if (currentGrantId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户没有该数据源的有效授权");
        }
        DataSourceGrantRecord grant = grantRepository.findById(currentGrantId).orElse(null);
        if (grant == null || grant.revoked() || grant.userId() != userId || grant.dataSourceId() != dataSourceId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前用户没有该数据源的有效授权");
        }
        return new ActiveGrant(
            user,
            dataSource,
            grant,
            codec.readTables(grant.allowedTablesJson()),
            codec.readOperations(grant.allowedOperationsJson()));
    }

    private UserRecord requireEnabledUser(long userId) {
        UserRecord user = userRepository.findById(userId)
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已失效"));
        if (!user.enabled()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "登录已失效");
        }
        return user;
    }

    private UserDataSourceResponse toResponse(
        DataSourceRecord dataSource,
        DataSourceGrantRecord grant,
        List<TableIdentity> tables,
        List<DataOperation> operations
    ) {
        List<DataOperation> effective = new ArrayList<>();
        for (DataOperation operation : operations) {
            if (dataSource.allowedOperations().contains(operation)) {
                effective.add(operation);
            }
        }
        return new UserDataSourceResponse(
            Long.toString(dataSource.id()),
            dataSource.name(),
            dataSource.enabled(),
            Long.toString(grant.id()),
            grant.version(),
            tables,
            operations,
            grant.allowTableInfo(),
            effective,
            grant.allowTableInfo() && dataSource.allowTableInfo());
    }
}
