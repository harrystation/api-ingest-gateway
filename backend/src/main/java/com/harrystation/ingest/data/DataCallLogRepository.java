package com.harrystation.ingest.data;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class DataCallLogRepository {

    private static final String INSERT_SQL =
        "INSERT INTO data_call_log (trace_id, request_id, token_id, data_source_id, input_plugin_code, "
            + "table_name, operation, status, input_rows, returned_rows, affected_rows, affected_rows_reliable, "
            + "transactional, queue_wait_ms, execution_ms, duration_ms, sql_state, vendor_code, error_code, "
            + "safe_error_message) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_COLUMNS =
        "SELECT id, trace_id, request_id, token_id, data_source_id, input_plugin_code, table_name, "
            + "operation, status, input_rows, returned_rows, affected_rows, affected_rows_reliable, "
            + "transactional, queue_wait_ms, execution_ms, duration_ms, sql_state, vendor_code, error_code, "
            + "safe_error_message, created_at FROM data_call_log";

    private static final RowMapper<DataCallLogView> ROW_MAPPER = (rs, rowNum) -> new DataCallLogView(
        rs.getLong("id"),
        rs.getString("trace_id"),
        rs.getString("request_id"),
        nullableLong(rs, "token_id"),
        nullableLong(rs, "data_source_id"),
        rs.getString("input_plugin_code"),
        rs.getString("table_name"),
        rs.getString("operation"),
        rs.getString("status"),
        nullableInteger(rs, "input_rows"),
        nullableInteger(rs, "returned_rows"),
        nullableInteger(rs, "affected_rows"),
        nullableBoolean(rs, "affected_rows_reliable"),
        nullableBoolean(rs, "transactional"),
        nullableLong(rs, "queue_wait_ms"),
        nullableLong(rs, "execution_ms"),
        nullableLong(rs, "duration_ms"),
        rs.getString("sql_state"),
        nullableInteger(rs, "vendor_code"),
        rs.getString("error_code"),
        rs.getString("safe_error_message"),
        toInstant(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbcTemplate;

    public DataCallLogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(DataCallLogEntry entry) {
        jdbcTemplate.update(INSERT_SQL, statement -> {
            setNullableString(statement, 1, entry.traceId());
            setNullableString(statement, 2, entry.requestId());
            setNullableLong(statement, 3, entry.tokenId());
            setNullableLong(statement, 4, entry.dataSourceId());
            setNullableString(statement, 5, entry.inputPluginCode());
            setNullableString(statement, 6, entry.tableName());
            setNullableString(statement, 7, entry.operation());
            statement.setString(8, entry.status());
            setNullableInt(statement, 9, entry.inputRows());
            setNullableInt(statement, 10, entry.returnedRows());
            setNullableInt(statement, 11, entry.affectedRows());
            setNullableBoolean(statement, 12, entry.affectedRowsReliable());
            setNullableBoolean(statement, 13, entry.transactional());
            setNullableLong(statement, 14, entry.queueWaitMs());
            setNullableLong(statement, 15, entry.executionMs());
            setNullableLong(statement, 16, entry.durationMs());
            setNullableString(statement, 17, entry.sqlState());
            setNullableInt(statement, 18, entry.vendorCode());
            setNullableString(statement, 19, entry.errorCode());
            setNullableString(statement, 20, entry.safeErrorMessage());
        });
    }

    public List<DataCallLogView> list(
        int limit,
        String requestId,
        String traceId,
        Long tokenId,
        Long dataSourceId,
        String operation,
        String status
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder(SELECT_COLUMNS).append(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        appendEquals(sql, args, "request_id", requestId);
        appendEquals(sql, args, "trace_id", traceId);
        appendEquals(sql, args, "token_id", tokenId);
        appendEquals(sql, args, "data_source_id", dataSourceId);
        appendEquals(sql, args, "operation", operation == null ? null : operation.trim().toUpperCase());
        appendEquals(sql, args, "status", status == null ? null : status.trim().toUpperCase());
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(safeLimit);
        return jdbcTemplate.query(sql.toString(), ROW_MAPPER, args.toArray());
    }

    private static void appendEquals(
        StringBuilder sql,
        List<Object> args,
        String column,
        Object value
    ) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            return;
        }
        sql.append(" AND ").append(column).append(" = ?");
        args.add(value);
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Boolean nullableBoolean(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static void setNullableString(PreparedStatement statement, int index, String value)
        throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    private static void setNullableLong(PreparedStatement statement, int index, Long value)
        throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.BIGINT);
        } else {
            statement.setLong(index, value);
        }
    }

    private static void setNullableInt(PreparedStatement statement, int index, Integer value)
        throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    private static void setNullableBoolean(PreparedStatement statement, int index, Boolean value)
        throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.BOOLEAN);
        } else {
            statement.setBoolean(index, value);
        }
    }
}
