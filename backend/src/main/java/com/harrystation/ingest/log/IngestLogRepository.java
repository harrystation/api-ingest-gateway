package com.harrystation.ingest.log;

import com.harrystation.ingest.common.PageParams;
import com.harrystation.ingest.common.PageResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "id");
        SORT_COLUMNS.put("createdAt", "created_at");
        SORT_COLUMNS.put("durationMs", "duration_ms");
    }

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

    public PageResponse<IngestLogResponse> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        Instant from,
        Instant to,
        Long apiKeyId,
        Long dataSourceId,
        String status,
        String requestId
    ) {
        PageParams params = PageParams.of(
            page,
            pageSize,
            sort,
            direction,
            SORT_COLUMNS.keySet(),
            "createdAt",
            "desc");
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND created_at < ?");
            args.add(Timestamp.from(to));
        }
        appendEquals(where, args, "api_key_id", apiKeyId);
        appendEquals(where, args, "data_source_id", dataSourceId);
        appendEquals(where, args, "status", status == null ? null : status.trim().toUpperCase());
        appendEquals(where, args, "request_id", requestId);

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM ingest_log" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<IngestLogResponse> items = jdbcTemplate.query(
            "SELECT id, api_key_id, data_source_id, table_name, request_id, row_count, affected_rows, "
                + "status, error_message, duration_ms, created_at FROM ingest_log"
                + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            ROW_MAPPER,
            pageArgs.toArray());
        return PageResponse.of(
            items,
            total == null ? 0 : total,
            params.page(),
            params.pageSize());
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

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
