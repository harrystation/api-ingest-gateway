package com.harrystation.ingest.audit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class AdminAuditRepository {

    private static final RowMapper<AdminAuditEntry> ROW_MAPPER = (rs, rowNum) -> new AdminAuditEntry(
        rs.getLong("id"),
        nullableLong(rs, "actor_id"),
        rs.getString("actor_username"),
        rs.getString("action"),
        rs.getString("object_type"),
        rs.getString("object_id"),
        rs.getString("result"),
        rs.getString("summary"),
        rs.getString("source_ip"),
        rs.getString("trace_id"),
        toInstant(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbcTemplate;

    public AdminAuditRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insert(
        Long actorId,
        String actorUsername,
        String action,
        String objectType,
        String objectId,
        String result,
        String summary,
        String sourceIp,
        String traceId
    ) {
        jdbcTemplate.update(
            "INSERT INTO admin_audit_log (actor_id, actor_username, action, object_type, object_id, "
                + "result, summary, source_ip, trace_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            actorId,
            actorUsername,
            action,
            objectType,
            objectId,
            result,
            summary,
            sourceIp,
            traceId);
    }

    public List<AdminAuditEntry> list(
        int limit,
        String actor,
        String action,
        String result,
        String objectType,
        String objectId
    ) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        StringBuilder sql = new StringBuilder(
            "SELECT id, actor_id, actor_username, action, object_type, object_id, result, summary, "
                + "source_ip, trace_id, created_at FROM admin_audit_log WHERE 1=1");
        List<Object> args = new ArrayList<>();
        appendEquals(sql, args, "actor_username", actor);
        appendContains(sql, args, "action", action);
        appendEquals(sql, args, "result", result == null ? null : result.trim().toUpperCase());
        appendEquals(sql, args, "object_type", objectType);
        appendEquals(sql, args, "object_id", objectId);
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(safeLimit);
        return jdbcTemplate.query(sql.toString(), ROW_MAPPER, args.toArray());
    }

    private static void appendEquals(
        StringBuilder sql,
        List<Object> args,
        String column,
        String value
    ) {
        if (value == null || value.isBlank()) {
            return;
        }
        sql.append(" AND ").append(column).append(" = ?");
        args.add(value.trim());
    }

    private static void appendContains(
        StringBuilder sql,
        List<Object> args,
        String column,
        String value
    ) {
        if (value == null || value.isBlank()) {
            return;
        }
        sql.append(" AND ").append(column).append(" LIKE ?");
        args.add("%" + value.trim() + "%");
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
