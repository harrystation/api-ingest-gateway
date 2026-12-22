package com.harrystation.ingest.audit;

import com.harrystation.ingest.common.PageParams;
import com.harrystation.ingest.common.PageResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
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

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "id");
        SORT_COLUMNS.put("createdAt", "created_at");
    }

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

    public PageResponse<AdminAuditEntry> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        Instant from,
        Instant to,
        String actor,
        String action,
        String result,
        String objectType,
        String objectId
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
        appendEquals(where, args, "actor_username", actor);
        appendContains(where, args, "action", action);
        appendEquals(where, args, "result", result == null ? null : result.trim().toUpperCase());
        appendEquals(where, args, "object_type", objectType);
        appendEquals(where, args, "object_id", objectId);

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_audit_log" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<AdminAuditEntry> items = jdbcTemplate.query(
            "SELECT id, actor_id, actor_username, action, object_type, object_id, result, summary, "
                + "source_ip, trace_id, created_at FROM admin_audit_log"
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
