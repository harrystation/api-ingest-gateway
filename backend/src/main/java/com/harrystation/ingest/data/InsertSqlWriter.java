package com.harrystation.ingest.data;

import com.harrystation.ingest.config.ConfigKeys;
import com.harrystation.ingest.config.SystemConfigService;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class InsertSqlWriter {

    private final SystemConfigService configService;

    public InsertSqlWriter(SystemConfigService configService) {
        this.configService = configService;
    }

    public InsertWriteResult write(
        Connection connection,
        ResolvedTable table,
        List<ColumnMetadata> columns,
        List<List<Object>> rows
    ) throws SQLException {
        if (columns.isEmpty() || rows.isEmpty()) {
            throw new IllegalArgumentException("columns and rows must not be empty");
        }
        String sql = insertSql(table, columns);
        int timeoutSeconds = configService.getInt(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, 10);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (timeoutSeconds > 0) {
                statement.setQueryTimeout(timeoutSeconds);
            }
            if (rows.size() == 1) {
                bindRow(statement, columns, rows.get(0));
                int count = statement.executeUpdate();
                return new InsertWriteResult((long) count, true);
            }
            boolean supportsBatch = connection.getMetaData().supportsBatchUpdates();
            if (!supportsBatch) {
                long affected = 0;
                for (List<Object> row : rows) {
                    bindRow(statement, columns, row);
                    affected += statement.executeUpdate();
                }
                return new InsertWriteResult(affected, true);
            }
            for (List<Object> row : rows) {
                bindRow(statement, columns, row);
                statement.addBatch();
            }
            int[] counts = statement.executeBatch();
            boolean unknown = false;
            long affected = 0;
            for (int count : counts) {
                if (count == Statement.SUCCESS_NO_INFO) {
                    unknown = true;
                } else if (count < 0) {
                    throw new SQLException("JDBC batch execution failed");
                } else {
                    affected += count;
                }
            }
            if (unknown) {
                return new InsertWriteResult(null, false);
            }
            return new InsertWriteResult(affected, true);
        }
    }

    private static String insertSql(ResolvedTable table, List<ColumnMetadata> columns) {
        String columnSql = columns.stream()
            .map(column -> table.sqlColumn(column.columnName()))
            .collect(Collectors.joining(", "));
        String valuesSql = columns.stream().map(column -> "?").collect(Collectors.joining(", "));
        return "INSERT INTO " + table.qualifiedTableSql() + " (" + columnSql + ") VALUES (" + valuesSql + ")";
    }

    private static void bindRow(
        PreparedStatement statement,
        List<ColumnMetadata> columns,
        List<Object> values
    ) throws SQLException {
        for (int i = 0; i < columns.size(); i++) {
            ColumnMetadata column = columns.get(i);
            Object value = values.get(i);
            int index = i + 1;
            if (value == null) {
                statement.setNull(index, column.sqlType());
            } else if (value instanceof BigDecimal decimal) {
                statement.setBigDecimal(index, decimal);
            } else if (value instanceof Boolean bool) {
                statement.setBoolean(index, bool);
            } else if (value instanceof Byte byteValue) {
                statement.setByte(index, byteValue);
            } else if (value instanceof Short shortValue) {
                statement.setShort(index, shortValue);
            } else if (value instanceof Integer intValue) {
                statement.setInt(index, intValue);
            } else if (value instanceof Long longValue) {
                statement.setLong(index, longValue);
            } else if (value instanceof Double doubleValue) {
                statement.setDouble(index, doubleValue);
            } else if (value instanceof Float floatValue) {
                statement.setFloat(index, floatValue);
            } else if (value instanceof String string) {
                statement.setString(index, string);
            } else {
                statement.setObject(index, value);
            }
        }
    }
}
