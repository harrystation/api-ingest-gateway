package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

public final class JdbcValueBinder {

    private JdbcValueBinder() {
    }

    public static void bindAll(
        PreparedStatement statement,
        int startIndex,
        List<ColumnMetadata> columns,
        List<Object> values
    ) throws SQLException {
        for (int i = 0; i < columns.size(); i++) {
            bind(statement, startIndex + i, columns.get(i), values.get(i));
        }
    }

    public static void bind(
        PreparedStatement statement,
        int index,
        ColumnMetadata column,
        Object value
    ) throws SQLException {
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
