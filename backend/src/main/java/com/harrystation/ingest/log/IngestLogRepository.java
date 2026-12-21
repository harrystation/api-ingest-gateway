package com.harrystation.ingest.log;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class IngestLogRepository {

    private static final RowMapper<IngestLogResponse> ROW_MAPPER = (rs, rowNum) -> {
        int rowCount = rs.getInt("row_count");
        Integer nullableRowCount = rs.wasNull() ? null : rowCount;
        int affectedRows = rs.getInt("affected_rows");
        Integer nullableAffectedRows = rs.wasNull() ? null : affectedRows;
        return new IngestLogResponse(
            rs.getLong("id"),
            nullableLong(rs, "api_key_id"),
            nullableLong(rs, "data_source_id"),
            rs.getString("table_name"),
            rs.getString("request_id"),
            nullableRowCount,
            nullableAffectedRows,
            rs.getString("status"),
            rs.getString("error_message"),
            nullableLong(rs, "duration_ms"),
            toInstant(rs.getTimestamp("created_at"))
        );
    };

    private final JdbcTemplate jdbcTemplate;

    public IngestLogRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(
        long apiKeyId,
        long dataSourceId,
        String tableName,
        String requestId,
        int rowCount,
        int affectedRows,
        String status,
        String errorMessage,
        long durationMs
    ) {
        jdbcTemplate.update(
            "INSERT INTO ingest_log (api_key_id, data_source_id, table_name, request_id, row_count, affected_rows, "
                + "status, error_message, duration_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            apiKeyId,
            dataSourceId,
            tableName,
            requestId,
            rowCount,
            affectedRows,
            status,
            errorMessage,
            durationMs);
    }

    public List<IngestLogResponse> list(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbcTemplate.query(
            "SELECT id, api_key_id, data_source_id, table_name, request_id, row_count, affected_rows, "
                + "status, error_message, duration_ms, created_at FROM ingest_log ORDER BY id DESC LIMIT ?",
            ROW_MAPPER,
            safeLimit);
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
