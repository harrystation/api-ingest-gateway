package com.harrystation.ingest.ingest;

import com.harrystation.ingest.common.ApiException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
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

@Component
public class JdbcInsertWriter {

    private static final int MAX_ROWS = 1000;
    private static final String[] TABLE_TYPES = {"TABLE", "BASE TABLE", "VIEW"};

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

    public WriteResult write(
        Connection connection,
        String dbType,
        String allowedTableName,
        List<Map<String, JsonNode>> rows
    ) throws SQLException {
        if (rows == null || rows.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "insert_data 不能为空");
        }
        String actualTable = resolveTableName(connection, allowedTableName);
        Map<String, ColumnInfo> columns = loadColumns(connection, dbType, actualTable);

        Map<List<String>, List<Map<String, JsonNode>>> groupedRows = new LinkedHashMap<>();
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            Map<String, JsonNode> rawRow = rows.get(rowIndex);
            Map<String, JsonNode> row = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> entry : rawRow.entrySet()) {
                ColumnInfo column = columns.get(entry.getKey());
                if (column == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "目标表不存在列: " + entry.getKey());
                }
                if (row.putIfAbsent(column.name(), entry.getValue()) != null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "列名重复（忽略大小写）: " + column.name());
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
            List<String> quotedColumns = columnNames.stream()
                .map(column -> quote(column, dbType))
                .toList();
            String sql = "INSERT INTO " + quote(actualTable, dbType)
                + " (" + String.join(", ", quotedColumns) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columnNames.size(), "?")) + ")";

            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (Map<String, JsonNode> row : groupRows) {
                    for (int i = 0; i < columnNames.size(); i++) {
                        String columnName = columnNames.get(i);
                        ColumnInfo column = columns.get(columnName);
                        bindValue(ps, i + 1, columnName, column.sqlType(), row.get(columnName));
                    }
                    ps.addBatch();
                }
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

    private String resolveTableName(Connection connection, String requestedTable) throws SQLException {
        DatabaseMetaData metaData = connection.getMetaData();
        String catalog = connection.getCatalog();
        String schema = null;
        try {
            schema = connection.getSchema();
        } catch (SQLException ignored) {
            // Some drivers do not support getSchema().
        }
        String actual = findTable(metaData, catalog, schema, requestedTable);
        if (actual == null && schema != null) {
            actual = findTable(metaData, catalog, null, requestedTable);
        }
        if (actual == null) {
            actual = findTable(metaData, null, schema, requestedTable);
        }
        if (actual == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "目标表不存在: " + requestedTable);
        }
        return actual;
    }

    private String findTable(DatabaseMetaData metaData, String catalog, String schema, String requestedTable)
        throws SQLException {
        try (ResultSet rs = metaData.getTables(catalog, schema, "%", TABLE_TYPES)) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (name != null && name.equalsIgnoreCase(requestedTable)) {
                    return name;
                }
            }
        }
        return null;
    }

    private Map<String, ColumnInfo> loadColumns(Connection connection, String dbType, String actualTable) {
        Map<String, ColumnInfo> columns = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        String sql = "SELECT * FROM " + quote(actualTable, dbType) + " WHERE 1 = 0";
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            ResultSetMetaData metaData = rs.getMetaData();
            for (int i = 1; i <= metaData.getColumnCount(); i++) {
                String name = metaData.getColumnName(i);
                columns.put(name, new ColumnInfo(name, metaData.getColumnType(i)));
            }
            return columns;
        } catch (SQLException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "无法读取目标表结构: " + actualTable);
        }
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

    private static String quote(String identifier, String dbType) {
        if ("mysql".equalsIgnoreCase(dbType) || "starrocks".equalsIgnoreCase(dbType)) {
            return "`" + identifier.replace("`", "``") + "`";
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    public record WriteResult(int rowCount, int affectedRows) {
    }

    private record ColumnInfo(String name, int sqlType) {
    }
}
