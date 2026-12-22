package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.common.JdbcErrors;
import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.data.dto.OperationResults;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class SelectSqlExecutor {

    private final SystemConfigService configService;
    private final ResponseSizeGuard responseSizeGuard;

    public SelectSqlExecutor(SystemConfigService configService, ResponseSizeGuard responseSizeGuard) {
        this.configService = configService;
        this.responseSizeGuard = responseSizeGuard;
    }

    public OperationResults.SelectResult execute(
        Connection connection,
        ResolvedTable table,
        SelectPlan plan
    ) {
        String sql = selectSql(table, plan);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int timeoutSeconds = configService.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10);
            if (timeoutSeconds > 0) {
                statement.setQueryTimeout(timeoutSeconds);
            }
            statement.setMaxRows(plan.limit() + 1);
            JdbcValueBinder.bindAll(
                statement,
                1,
                plan.where().parameterColumns(),
                plan.where().parameters());

            List<Map<String, Object>> rows = new ArrayList<>(plan.limit());
            long usedBytes = 2;
            int maxResponseBytes = responseSizeGuard.maxSelectResponseBytes();
            try (ResultSet result = statement.executeQuery()) {
                for (int i = 0; i < plan.limit() && result.next(); i++) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int columnIndex = 0; columnIndex < plan.columns().size(); columnIndex++) {
                        ColumnMetadata column = plan.columns().get(columnIndex);
                        row.put(column.columnName(),
                            SelectValueConverter.read(result, columnIndex + 1, column));
                    }
                    int rowBytes = responseSizeGuard.rowBytes(row);
                    long separator = rows.isEmpty() ? 0 : 1;
                    if (usedBytes + separator + rowBytes > maxResponseBytes) {
                        throw new ApiException(
                            HttpStatus.UNPROCESSABLE_ENTITY,
                            "RESPONSE_TOO_LARGE",
                            "查询响应超过大小上限");
                    }
                    usedBytes += separator + rowBytes;
                    rows.add(row);
                }
                boolean truncated = rows.size() == plan.limit() && result.next();
                return new OperationResults.SelectResult(
                    "SELECT",
                    table.table(),
                    rows,
                    rows.size(),
                    truncated);
            }
        } catch (ApiException ex) {
            throw ex;
        } catch (SQLException ex) {
            throw JdbcErrors.targetError(ex);
        }
    }

    private static String selectSql(ResolvedTable table, SelectPlan plan) {
        String columns = plan.columns().stream()
            .map(column -> table.sqlColumn(column.columnName()))
            .collect(Collectors.joining(", "));
        String sql = "SELECT " + columns + " FROM " + table.qualifiedTableSql();
        if (!plan.where().sql().isEmpty()) {
            sql += " " + plan.where().sql();
        }
        return sql;
    }
}
