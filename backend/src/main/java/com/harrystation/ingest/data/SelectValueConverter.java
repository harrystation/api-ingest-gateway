package com.harrystation.ingest.data;

import com.harrystation.ingest.metadata.ColumnMetadata;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZonedDateTime;

/**
 * Converts JDBC result values to bounded JSON-friendly values. BIGINT and
 * DECIMAL/NUMERIC are returned as strings; binary/LOB/object families are not
 * selected by the Step 5 result path.
 */
public final class SelectValueConverter {

    private SelectValueConverter() {
    }

    public static boolean supports(ColumnMetadata column) {
        return switch (column.sqlType()) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT,
                Types.DECIMAL, Types.NUMERIC, Types.FLOAT, Types.REAL, Types.DOUBLE,
                Types.BOOLEAN, Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
                Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR,
                Types.DATE, Types.TIME, Types.TIME_WITH_TIMEZONE,
                Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> true;
            case Types.BIT -> column.columnSize() <= 1;
            default -> false;
        };
    }

    public static boolean isText(ColumnMetadata column) {
        return switch (column.sqlType()) {
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
                Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR -> true;
            default -> false;
        };
    }

    public static Object read(ResultSet result, int index, ColumnMetadata column) throws SQLException {
        return switch (column.sqlType()) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER -> {
                int value = result.getInt(index);
                yield result.wasNull() ? null : value;
            }
            case Types.BIGINT -> {
                String value = result.getString(index);
                yield result.wasNull() ? null : value;
            }
            case Types.DECIMAL, Types.NUMERIC -> {
                BigDecimal value = result.getBigDecimal(index);
                yield value == null ? null : value.toPlainString();
            }
            case Types.FLOAT, Types.REAL, Types.DOUBLE -> {
                double value = result.getDouble(index);
                if (result.wasNull()) {
                    yield null;
                }
                if (!Double.isFinite(value)) {
                    throw new SQLException("Target returned a non-finite floating point value");
                }
                yield value;
            }
            case Types.BOOLEAN, Types.BIT -> {
                boolean value = result.getBoolean(index);
                yield result.wasNull() ? null : value;
            }
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
                Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR -> throw new SQLException(
                    "Text columns must be read through the bounded reader");
            case Types.DATE -> date(result, index);
            case Types.TIME -> time(result, index);
            case Types.TIME_WITH_TIMEZONE -> timeWithZone(result, index);
            case Types.TIMESTAMP -> timestamp(result, index);
            case Types.TIMESTAMP_WITH_TIMEZONE -> timestampWithZone(result, index);
            default -> throw new SQLException("Unsupported SELECT result type: " + column.sqlType());
        };
    }

    private static Object date(ResultSet result, int index) throws SQLException {
        Object raw = result.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof LocalDate localDate) {
            return localDate.toString();
        }
        if (raw instanceof LocalDateTime localDateTime) {
            return localDateTime.toLocalDate().toString();
        }
        if (raw instanceof java.sql.Date sqlDate) {
            return sqlDate.toLocalDate().toString();
        }
        return result.getString(index);
    }

    private static Object time(ResultSet result, int index) throws SQLException {
        Object raw = result.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof LocalTime localTime) {
            return localTime.toString();
        }
        if (raw instanceof OffsetTime offsetTime) {
            return offsetTime.toLocalTime().toString();
        }
        if (raw instanceof java.sql.Time sqlTime) {
            return sqlTime.toLocalTime().toString();
        }
        return result.getString(index);
    }

    private static Object timeWithZone(ResultSet result, int index) throws SQLException {
        Object raw = result.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof OffsetTime offsetTime) {
            return offsetTime.toString();
        }
        if (raw instanceof LocalTime localTime) {
            return localTime.toString();
        }
        if (raw instanceof java.sql.Time sqlTime) {
            return sqlTime.toLocalTime().toString();
        }
        return result.getString(index);
    }

    private static Object timestamp(ResultSet result, int index) throws SQLException {
        Object raw = result.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof LocalDateTime localDateTime) {
            return localDateTime.toString();
        }
        if (raw instanceof Timestamp timestamp) {
            return timestamp.toLocalDateTime().toString();
        }
        if (raw instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toLocalDateTime().toString();
        }
        if (raw instanceof java.util.Date date) {
            return new Timestamp(date.getTime()).toLocalDateTime().toString();
        }
        return result.getString(index);
    }

    private static Object timestampWithZone(ResultSet result, int index) throws SQLException {
        Object raw = result.getObject(index);
        if (raw == null) {
            return null;
        }
        if (raw instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toString();
        }
        if (raw instanceof ZonedDateTime zonedDateTime) {
            return zonedDateTime.toOffsetDateTime().toString();
        }
        if (raw instanceof LocalDateTime localDateTime) {
            return localDateTime.toString();
        }
        if (raw instanceof Timestamp timestamp) {
            return timestamp.toInstant().toString();
        }
        return result.getString(index);
    }
}
