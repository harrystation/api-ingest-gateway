package com.harrystation.ingest.grant;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.data.PhysicalTableResolver;
import com.harrystation.ingest.data.ResolvedTable;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRegistry;
import com.harrystation.ingest.token.TableIdentity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Validates configured grant tables against real JDBC metadata. This is a
 * configuration-time check only; runtime authorization must resolve tables
 * again in the data plane.
 */
@Component
public class GrantTableValidator {

    private final DataSourceRegistry dataSourceRegistry;
    private final PhysicalTableResolver physicalTableResolver;

    public GrantTableValidator(
        DataSourceRegistry dataSourceRegistry,
        PhysicalTableResolver physicalTableResolver
    ) {
        this.dataSourceRegistry = dataSourceRegistry;
        this.physicalTableResolver = physicalTableResolver;
    }

    /**
     * Must be called outside any metadata database row-lock transaction.
     * Returns normalized physical identities; duplicate physical tables are
     * rejected instead of silently collapsing aliases.
     */
    public List<TableIdentity> resolveAndNormalize(
        DataSourceRecord dataSource,
        List<TableIdentity> requestedTables
    ) {
        return resolveAuthorizedAndNormalize(dataSource, requestedTables, requestedTables, true);
    }

    /**
     * Resolves user-requested table identities against the grant's canonical
     * allowed tables. With notFoundAsBadRequest=false, a nonexistent or
     * unauthorized table is a uniform 403 to avoid probing.
     */
    public List<TableIdentity> resolveAuthorizedAndNormalize(
        DataSourceRecord dataSource,
        List<TableIdentity> authorizedTables,
        List<TableIdentity> requestedTables,
        boolean notFoundAsBadRequest
    ) {
        if (requestedTables == null || requestedTables.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "至少授权一张表");
        }
        List<TableIdentity> normalizedRequest = new ArrayList<>(requestedTables.size());
        for (TableIdentity table : requestedTables) {
            if (table == null || table.table() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许表必须包含 table");
            }
            if (tooLong(table.catalog()) || tooLong(table.schema()) || tooLong(table.table())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "允许表标识长度超过上限");
            }
            normalizedRequest.add(table);
        }

        List<TableIdentity> resolvedIdentities = new ArrayList<>(normalizedRequest.size());
        Set<TableIdentity> unique = new LinkedHashSet<>();
        try (Connection connection = dataSourceRegistry.getConnection(dataSource.id())) {
            for (TableIdentity requested : normalizedRequest) {
                ResolvedTable resolved = physicalTableResolver.resolveAuthorized(
                    connection,
                    dataSource,
                    authorizedTables,
                    requested,
                    "表不存在或无权访问",
                    notFoundAsBadRequest);
                TableIdentity physical = new TableIdentity(
                    resolved.catalog(),
                    resolved.schema(),
                    resolved.table());
                if (!unique.add(physical)) {
                    throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "授权表存在重复的物理表: " + physical.table());
                }
                resolvedIdentities.add(physical);
            }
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
        return List.copyOf(resolvedIdentities);
    }

    private static boolean tooLong(String value) {
        return value != null && value.length() > 255;
    }
}
