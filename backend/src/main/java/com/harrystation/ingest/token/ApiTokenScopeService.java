package com.harrystation.ingest.token;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.dto.DataOperation;
import com.harrystation.ingest.datasource.DataSourceRecord;
import com.harrystation.ingest.datasource.DataSourceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class ApiTokenScopeService {

    private final DataSourceRepository dataSourceRepository;

    public ApiTokenScopeService(DataSourceRepository dataSourceRepository) {
        this.dataSourceRepository = dataSourceRepository;
    }

    public void requireOperation(AuthenticatedApiToken token, DataOperation operation) {
        if (operation == null
            || !token.allowedOperations().contains(operation)
            || !token.plugin().operations().contains(operation)) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "Token 未授权该操作");
        }
    }

    /**
     * Exact structured identity match. Omitted catalog/schema are null and only
     * match null; no value is treated as a wildcard.
     */
    public void requireTable(AuthenticatedApiToken token, String catalog, String schema, String table) {
        TableIdentity requested = new TableIdentity(catalog, schema, table);
        if (requested.table() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "table 不能为空");
        }
        if (!token.allowedTables().contains(requested)) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "Token 未授权该表");
        }
    }

    public DataSourceRecord requireDataSource(AuthenticatedApiToken token, Long requestedDataSourceId) {
        if (requestedDataSourceId != null && requestedDataSourceId != token.dataSourceId()) {
            throw new ApiException(
                HttpStatus.FORBIDDEN,
                "FORBIDDEN",
                "Token 未授权该数据源");
        }
        return requireDataSource(token);
    }

    public DataSourceRecord requireDataSource(AuthenticatedApiToken token) {
        DataSourceRecord dataSource = dataSourceRepository.findById(token.dataSourceId())
            .orElseThrow(() -> new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "DATASOURCE_UNAVAILABLE",
                "数据源不可用"));
        if (!dataSource.enabled()) {
            throw new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "DATASOURCE_UNAVAILABLE",
                "数据源不可用");
        }
        return dataSource;
    }
}
