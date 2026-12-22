package com.harrystation.ingest.data;

import com.harrystation.ingest.common.ApiException;
import com.harrystation.ingest.metadata.ColumnMetadata;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Types;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneId;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Strict conversion from JSON values to JDBC-bindable Java values for the new
 * data path. Numeric strings are accepted for numeric columns because the
 * public contract uses strings for large integers and decimals; booleans are
 * accepted only as JSON booleans. Unsupported JDBC families fail closed.
 */
@Component
public class StrictJsonValueBinder {

    public Object convert(JsonNode node, ColumnMetadata column, ZoneId zone) {
        if (node == null || node.isNull()) {
            return null;
        }
        int sqlType = column.sqlType();
        return switch (sqlType) {
            case Types.TINYINT -> integer(node, column, -128L, 127L, BigInteger::byteValueExact);
            case Types.SMALLINT -> integer(node, column, Short.MIN_VALUE, Short.MAX_VALUE, BigInteger::shortValueExact);
            case Types.INTEGER -> integer(node, column, Integer.MIN_VALUE, Integer.MAX_VALUE, BigInteger::intValueExact);
            case Types.BIGINT -> integer(
                node,
                column,
                Long.MIN_VALUE,
                Long.MAX_VALUE,
                BigInteger::longValueExact);
            case Types.DECIMAL, Types.NUMERIC -> decimal(node, column);
            case Types.FLOAT, Types.REAL, Types.DOUBLE -> floating(node, column);
            case Types.BOOLEAN, Types.BIT -> bool(node, column);
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
                Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR -> text(node, column);
            case Types.DATE -> date(node, column);
            case Types.TIME -> time(node, column);
            case Types.TIME_WITH_TIMEZONE -> offsetTime(node, column);
            case Types.TIMESTAMP -> timestamp(node, column, zone);
            case Types.TIMESTAMP_WITH_TIMEZONE -> timestampWithZone(node, column, zone);
            default -> throw new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                "TYPE_UNSUPPORTED",
                "列 " + column.columnName() + " 的类型暂不支持");
        };
    }

    private static Object integer(
        JsonNode node,
        ColumnMetadata column,
        long min,
        long max,
        java.util.function.Function<BigInteger, Object> converter
    ) {
        BigInteger value = toBigInteger(node, column);
        if (value.compareTo(BigInteger.valueOf(min)) < 0
            || value.compareTo(BigInteger.valueOf(max)) > 0) {
            throw invalid(column, "整数超出目标列范围");
        }
        try {
            return converter.apply(value);
        } catch (ArithmeticException ex) {
            throw invalid(column, "整数超出目标列范围");
        }
    }

    private static BigInteger toBigInteger(JsonNode node, ColumnMetadata column) {
        if (node.isIntegralNumber()) {
            return node.bigIntegerValue();
        }
        if (node.isTextual()) {
            String text = node.asText().trim();
            if (!text.matches("[+-]?\\d+")) {
                throw invalid(column, "值类型不正确");
            }
            try {
                return new BigInteger(text);
            } catch (NumberFormatException ex) {
                throw invalid(column, "值类型不正确");
            }
        }
        throw invalid(column, "值类型不正确");
    }

    private static Object decimal(JsonNode node, ColumnMetadata column) {
        BigDecimal value;
        try {
            if (node.isNumber()) {
                value = node.decimalValue();
            } else if (node.isTextual()) {
                value = new BigDecimal(node.asText().trim());
            } else {
                throw invalid(column, "值类型不正确");
            }
        } catch (NumberFormatException ex) {
            throw invalid(column, "值类型不正确");
        }
        BigDecimal normalized = value.stripTrailingZeros();
        int scale = Math.max(normalized.scale(), 0);
        int integerDigits = Math.max(normalized.precision() - normalized.scale(), 0);
        int columnScale = column.decimalDigits() == null ? 0 : Math.max(column.decimalDigits(), 0);
        if (column.columnSize() > 0
            && (scale > columnScale || integerDigits > column.columnSize() - columnScale)) {
            throw invalid(column, "数值精度或小数位超出目标列范围");
        }
        return normalized;
    }

    private static Object floating(JsonNode node, ColumnMetadata column) {
        double value;
        try {
            if (node.isNumber()) {
                value = node.doubleValue();
            } else if (node.isTextual()) {
                value = Double.parseDouble(node.asText().trim());
            } else {
                throw invalid(column, "值类型不正确");
            }
        } catch (NumberFormatException ex) {
            throw invalid(column, "值类型不正确");
        }
        if (!Double.isFinite(value)) {
            throw invalid(column, "数值超出目标列范围");
        }
        return value;
    }

    private static Object bool(JsonNode node, ColumnMetadata column) {
        if (!node.isBoolean()) {
            throw invalid(column, "布尔列只接受 JSON 布尔值");
        }
        return node.asBoolean();
    }

    private static Object text(JsonNode node, ColumnMetadata column) {
        if (!node.isTextual()) {
            throw invalid(column, "字符串列只接受 JSON 字符串");
        }
        return node.asText();
    }

    private static Object date(JsonNode node, ColumnMetadata column) {
        if (!node.isTextual()) {
            throw invalid(column, "日期列只接受 JSON 字符串");
        }
        try {
            return LocalDate.parse(node.asText().trim());
        } catch (DateTimeException ex) {
            throw invalid(column, "日期格式不正确");
        }
    }

    private static Object time(JsonNode node, ColumnMetadata column) {
        if (!node.isTextual()) {
            throw invalid(column, "时间列只接受 JSON 字符串");
        }
        try {
            return LocalTime.parse(node.asText().trim());
        } catch (DateTimeException ex) {
            throw invalid(column, "时间格式不正确");
        }
    }

    private static Object offsetTime(JsonNode node, ColumnMetadata column) {
        if (!node.isTextual()) {
            throw invalid(column, "时间列只接受 JSON 字符串");
        }
        try {
            return OffsetTime.parse(node.asText().trim());
        } catch (DateTimeException ex) {
            throw invalid(column, "带时区时间格式不正确");
        }
    }

    private static Object timestamp(JsonNode node, ColumnMetadata column, ZoneId zone) {
        if (!node.isTextual()) {
            throw invalid(column, "时间戳列只接受 JSON 字符串");
        }
        String text = node.asText().trim();
        try {
            return LocalDateTime.parse(text.replace(' ', 'T'));
        } catch (DateTimeException ignored) {
            // Try an explicit offset or instant below.
        }
        try {
            return OffsetDateTime.parse(text).atZoneSameInstant(zone).toLocalDateTime();
        } catch (DateTimeException ignored) {
            // Try an instant below.
        }
        try {
            return LocalDateTime.ofInstant(Instant.parse(text), zone);
        } catch (DateTimeException ignored) {
            // Try a date-only value below.
        }
        if (text.length() == 10) {
            try {
                return LocalDate.parse(text).atStartOfDay();
            } catch (DateTimeException ignored) {
                // Fall through to the type error.
            }
        }
        throw invalid(column, "时间戳格式不正确");
    }

    private static Object timestampWithZone(JsonNode node, ColumnMetadata column, ZoneId zone) {
        if (!node.isTextual()) {
            throw invalid(column, "带时区时间戳列只接受 JSON 字符串");
        }
        String text = node.asText().trim();
        try {
            return OffsetDateTime.parse(text);
        } catch (DateTimeException ignored) {
            // Try a local timestamp plus the data source zone below.
        }
        try {
            return LocalDateTime.parse(text.replace(' ', 'T')).atZone(zone).toOffsetDateTime();
        } catch (DateTimeException ignored) {
            // Try an instant below.
        }
        try {
            return Instant.parse(text).atZone(zone).toOffsetDateTime();
        } catch (DateTimeException ignored) {
            // Try a date-only value below.
        }
        if (text.length() == 10) {
            try {
                return LocalDate.parse(text).atStartOfDay(zone).toOffsetDateTime();
            } catch (DateTimeException ignored) {
                // Fall through to the type error.
            }
        }
        throw invalid(column, "带时区时间戳格式不正确");
    }

    private static ApiException invalid(ColumnMetadata column, String detail) {
        return new ApiException(
            HttpStatus.BAD_REQUEST,
            "VALIDATION_ERROR",
            "列 " + column.columnName() + " 的" + detail);
    }
}
