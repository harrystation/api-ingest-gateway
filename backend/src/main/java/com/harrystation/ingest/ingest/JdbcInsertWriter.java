package com.harrystation.ingest.ingest;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.data.DataExecutionControl;
import com.harrystation.ingest.data.ResolvedTable;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Legacy row/type compatibility path for /api/insert. Table authorization and
 * physical identity are resolved by the shared physical resolver before this
 * writer is called; this class keeps the old permissive row grouping and type
 * conversion behavior for existing clients.
 */
@Component
public class JdbcInsertWriter {

    private static final int MAX_ROWS = 1000;

    public List<Map<String, JsonNode>> parseRows(JsonNode insertData) {
        if (insertData == null || insertData.isNull()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 不能为空");
        }
        List<JsonNode> nodes = new ArrayList<>();
        if (insertData.isArray()) {
            if (insertData.size() == 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 不能是空数组");
            }
            if (insertData.size() > MAX_ROWS) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "一次最多写入 " + MAX_ROWS + " 行");
            }
            for (int i = 0; i < insertData.size(); i++) {
                nodes.add(insertData.get(i));
            }
        } else if (insertData.isObject()) {
            nodes.add(insertData);
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 必须是对象或对象数组");
        }

        List<Map<String, JsonNode>> rows = new ArrayList<>(nodes.size());
        for (int rowIndex = 0; rowIndex < nodes.size(); rowIndex++) {
            JsonNode node = nodes.get(rowIndex);
            if (!node.isObject()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 第 " + (rowIndex + 1) + " 行必须是对象");
            }
            Map<String, JsonNode> row = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                row.put(property.getKey(), property.getValue());
            }
            if (row.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 第 " + (rowIndex + 1) + " 行不能是空对象");
            }
            rows.add(row);
        }
        return rows;
    }

    public WriteResult writeResolved(
        Connection connection,
        ResolvedTable table,
        List<Map<String, JsonNode>> rows
    ) throws SQLException {
        if (rows == null || rows.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 不能为空");
        }
        DataExecutionControl.ensureActiveIfCurrent();
        Map<String, ColumnMetadata> columns = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (ColumnMetadata column : table.columns()) {
            columns.put(column.columnName(), column);
        }

        Map<List<String>, List<Map<String, JsonNode>>> groupedRows = new LinkedHashMap<>();
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Map<String, JsonNode> rawRow = rows.get(rowIndex);
            Map<String, JsonNode> row = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> entry : rawRow.entrySet()) {
                ColumnMetadata column = columns.get(entry.getKey());
                if (column == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "目标表不存在列: " + entry.getKey());
                }
                if (row.putIfAbsent(column.columnName(), entry.getValue()) != null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "列名重复（忽略大小写）: " + column.columnName());
                }
            }
            if (row.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 第 " + (rowIndex + 1) + " 行没有可写入的列");
            }
            List<String> groupKey = new ArrayList<>(row.keySet());
            Collections.sort(groupKey);
            groupedRows.computeIfAbsent(groupKey, key -> new ArrayList<>()).add(row);
        }

        int affectedRows = 0;
        for (Map.Entry<List<String>, List<Map<String, JsonNode>>> group : groupedRows.entrySet()) {
            List<String> columnNames = group.getKey();
            List<Map<String, JsonNode>> groupRows = group.getValue();
            String columnSql = String.join(", ", columnNames.stream().map(table::sqlColumn).toList());
            String sql = "INSERT INTO " + table.qualifiedTableSql() + " (" + columnSql + ") VALUES ("
                + String.join(", ", Collections.nCopies(columnNames.size(), "?")) + ")";

            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                DataExecutionControl.registerStatementIfCurrent(ps);
                int timeoutSeconds = DataExecutionControl.effectiveStatementTimeoutSeconds(10);
                if (timeoutSeconds > 0) {
                    ps.setQueryTimeout(timeoutSeconds);
                }
                for (Map<String, JsonNode> row : groupRows) {
                    for (int i = 0; i < columnNames.size(); i++) {
                        String columnName = columnNames.get(i);
                        ColumnMetadata column = columns.get(columnName);
                        bindValue(ps, i + 1, column.columnName(), column.sqlType(), row.get(columnName));
                    }
                    ps.addBatch();
                }
                DataExecutionControl.ensureActiveIfCurrent();
                int[] updateCounts = ps.executeBatch();
                boolean unknown = false;
                int groupAffected = 0;
                for (int count : updateCounts) {
                    if (count >= 0) {
                        groupAffected += count;
                    } else if (count == Statement.SUCCESS_NO_INFO) {
                        unknown = true;
                    } else {
                        throw new SQLException("批量写入失败");
                    }
                }
                affectedRows += unknown ? groupRows.size() : groupAffected;
            }
        }
        return new WriteResult(rows.size(), affectedRows);
    }

    private void bindValue(PreparedStatement ps, int index, String column, int sqlType, JsonNode node)
        throws SQLException {
        if (node == null || node.isNull()) {
            ps.setNull(index, sqlType);
            return;
        }
        switch (sqlType) {
            case Types.BIGINT -> ps.setLong(index, toLong(node, column));
            case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> ps.setInt(index, toInt(node, column));
            case Types.DECIMAL, Types.NUMERIC -> ps.setBigDecimal(index, toBigDecimal(node, column));
            case Types.DOUBLE, Types.FLOAT, Types.REAL -> ps.setDouble(index, toDouble(node, column));
            case Types.BOOLEAN, Types.BIT -> ps.setBoolean(index, toBoolean(node, column));
            case Types.DATE -> ps.setObject(index, toLocalDate(node, column));
            case Types.TIME -> ps.setObject(index, toLocalTime(node, column));
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> ps.setObject(index, toLocalDateTime(node, column));
            default -> {
                if (node.isObject() || node.isArray()) {
                    ps.setString(index, node.toString());
                } else {
                    ps.setString(index, node.asText());
                }
            }
        }
    }

    private static long toLong(JsonNode node, String column) {
        try {
            if (node.isNumber()) {
                return node.asLong();
            }
            if (node.isTextual()) {
                return Long.parseLong(node.asText().trim());
            }
            if (node.isBoolean()) {
                return node.asBoolean() ? 1L : 0L;
            }
        } catch (NumberFormatException ignored) {
            // Fall through to the standard type error.
        }
        throw typeError(column, "整数");
    }

    private static int toInt(JsonNode node, String column) {
        long value = toLong(node, column);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            throw typeError(column, "整数");
        }
        return (int) value;
    }

    private static BigDecimal toBigDecimal(JsonNode node, String column) {
        try {
            if (node.isNumber()) {
                return node.decimalValue();
            }
            if (node.isTextual()) {
                return new BigDecimal(node.asText().trim());
            }
        } catch (NumberFormatException ignored) {
            // Fall through to the standard type error.
        }
        throw typeError(column, "数字");
    }

    private static double toDouble(JsonNode node, String column) {
        try {
            if (node.isNumber()) {
                return node.asDouble();
            }
            if (node.isTextual()) {
                return Double.parseDouble(node.asText().trim());
            }
        } catch (NumberFormatException ignored) {
            // Fall through to the standard type error.
        }
        throw typeError(column, "数字");
    }

    private static boolean toBoolean(JsonNode node, String column) {
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isNumber()) {
            return node.asInt() != 0;
        }
        if (node.isTextual()) {
            String value = node.asText().trim().toLowerCase();
            if (value.equals("true") || value.equals("1")) {
                return true;
            }
            if (value.equals("false") || value.equals("0")) {
                return false;
            }
        }
        throw typeError(column, "布尔值");
    }

    private static LocalDate toLocalDate(JsonNode node, String column) {
        if (node.isTextual()) {
            try {
                return LocalDate.parse(node.asText().trim());
            } catch (DateTimeParseException ignored) {
                // Try a datetime and keep its date part below.
            }
            try {
                return LocalDateTime.parse(node.asText().trim().replace(' ', 'T')).toLocalDate();
            } catch (DateTimeParseException ignored) {
                // Fall through.
            }
        }
        throw typeError(column, "日期");
    }

    private static LocalTime toLocalTime(JsonNode node, String column) {
        if (node.isTextual()) {
            try {
                return LocalTime.parse(node.asText().trim());
            } catch (DateTimeParseException ignored) {
                // Fall through.
            }
        }
        throw typeError(column, "时间");
    }

    private static LocalDateTime toLocalDateTime(JsonNode node, String column) {
        if (node.isTextual()) {
            String text = node.asText().trim();
            try {
                return LocalDateTime.parse(text.replace(' ', 'T'));
            } catch (DateTimeParseException ignored) {
                // Try offset datetime and date-only below.
            }
            try {
                return OffsetDateTime.parse(text).toLocalDateTime();
            } catch (DateTimeParseException ignored) {
                // Fall through.
            }
            if (text.length() == 10) {
                try {
                    return LocalDate.parse(text).atStartOfDay();
                } catch (DateTimeParseException ignored) {
                    // Fall through.
                }
            }
        }
        throw typeError(column, "时间戳");
    }

    private static ApiException typeError(String column, String expected) {
        return new ApiException(HttpStatus.BAD_REQUEST, "列 " + column + " 的值不是合法的" + expected);
    }

    public record WriteResult(int rowCount, int affectedRows) {
    }
}
