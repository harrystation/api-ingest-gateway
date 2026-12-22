package com.harrystation.ingest.data;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DataCallLogRepository {

    private static final String INSERT_SQL =
        "INSERT INTO data_call_log (trace_id, request_id, token_id, data_source_id, input_plugin_code, "
            + "table_name, operation, status, input_rows, returned_rows, affected_rows, affected_rows_reliable, "
            + "transactional, queue_wait_ms, execution_ms, duration_ms, sql_state, vendor_code, error_code, "
            + "safe_error_message) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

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
