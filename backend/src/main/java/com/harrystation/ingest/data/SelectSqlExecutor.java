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
        DataExecutionControl.ensureActiveIfCurrent();
        ResponseBudget budget = new ResponseBudget(responseSizeGuard.maxSelectResponseBytes());
        budget.consume(2);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            DataExecutionControl.registerStatementIfCurrent(statement);
            int timeoutSeconds = DataExecutionControl.effectiveStatementTimeoutSeconds(
                configService.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10));
            if (timeoutSeconds > 0) {
                statement.setQueryTimeout(timeoutSeconds);
            }
            statement.setMaxRows(plan.limit() + 1);
            // Application limits bound what this executor reads and retains.
            // JDBC drivers may still prefetch rows/columns into their own buffers;
            // this fetch size is only a hint and cannot guarantee driver memory.
            statement.setFetchSize(Math.min(plan.limit() + 1, 1000));
            JdbcValueBinder.bindAll(
                statement,
                1,
                plan.where().parameterColumns(),
                plan.where().parameters());

            List<Map<String, Object>> rows = new ArrayList<>(plan.limit());
            try (ResultSet result = statement.executeQuery()) {
                for (int i = 0; i < plan.limit() && result.next(); i++) {
                    if (!rows.isEmpty()) {
                        budget.consume(1);
                    }
                    budget.consume(1);
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int columnIndex = 0; columnIndex < plan.columns().size(); columnIndex++) {
                        ColumnMetadata column = plan.columns().get(columnIndex);
                        if (columnIndex > 0) {
                            budget.consume(1);
                        }
                        budget.consume(JsonStringBytes.quotedBytes(column.columnName()));
                        budget.consume(1);
                        Object value;
                        if (SelectValueConverter.isText(column)) {
                            value = BoundedJsonTextReader.read(result, columnIndex + 1, budget);
                        } else {
                            value = SelectValueConverter.read(result, columnIndex + 1, column);
                            if (value == null) {
                                budget.consume(4);
                            } else if (value instanceof String string) {
                                budget.consume(JsonStringBytes.quotedBytes(string));
                            } else {
                                budget.consume(responseSizeGuard.countJsonBytes(value, budget.remaining()));
                            }
                        }
                        row.put(column.columnName(), value);
                    }
                    budget.consume(1);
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
