package com.harrystation.ingest.cleanup;

import com.harrystation.ingest.common.GeneratedKeys;
import com.harrystation.ingest.common.PageParams;
import com.harrystation.ingest.common.PageResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class CleanupRunRepository {

    private static final Set<String> CLEANUP_TABLES =
        Set.of("data_call_log", "ingest_log", "admin_audit_log");

    private static final RowMapper<CleanupRun> ROW_MAPPER = (rs, rowNum) -> {
        long deleted = rs.getLong("deleted_rows");
        Long deletedRows = rs.wasNull() ? null : deleted;
        Timestamp finishedAt = rs.getTimestamp("finished_at");
        return new CleanupRun(
            rs.getLong("id"),
            rs.getString("task_code"),
            toInstant(rs.getTimestamp("started_at")),
            toInstant(finishedAt),
            deletedRows,
            rs.getString("status"),
            rs.getString("safe_error_message"));
    };

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "id");
        SORT_COLUMNS.put("startedAt", "started_at");
    }

    private final JdbcTemplate jdbcTemplate;

    public CleanupRunRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long start(String taskCode, Instant startedAt) {
        var keyHolder = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO cleanup_run (task_code, started_at, status) VALUES (?, ?, 'RUNNING')",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, taskCode);
            ps.setTimestamp(2, Timestamp.from(startedAt));
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public void finish(
        long id,
        Instant finishedAt,
        Long deletedRows,
        String status,
        String safeErrorMessage
    ) {
        jdbcTemplate.update(
            connection -> {
                PreparedStatement ps = connection.prepareStatement(
                    "UPDATE cleanup_run SET finished_at = ?, deleted_rows = ?, status = ?, "
                        + "safe_error_message = ? WHERE id = ?");
                ps.setTimestamp(1, Timestamp.from(finishedAt));
                if (deletedRows == null) {
                    ps.setNull(2, Types.BIGINT);
                } else {
                    ps.setLong(2, deletedRows);
                }
                ps.setString(3, status);
                if (safeErrorMessage == null) {
                    ps.setNull(4, Types.VARCHAR);
                } else {
                    ps.setString(4, safeErrorMessage);
                }
                ps.setLong(5, id);
                return ps;
            });
    }

    public List<CleanupRun> list(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        return jdbcTemplate.query(
            "SELECT id, task_code, started_at, finished_at, deleted_rows, status, safe_error_message "
                + "FROM cleanup_run ORDER BY id DESC LIMIT ?",
            ROW_MAPPER,
            safeLimit);
    }

    public PageResponse<CleanupRun> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        Instant from,
        Instant to,
        String taskCode,
        String status
    ) {
        PageParams params = PageParams.of(
            page,
            pageSize,
            sort,
            direction,
            SORT_COLUMNS.keySet(),
            "id",
            "desc");
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (from != null) {
            where.append(" AND started_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" AND started_at < ?");
            args.add(Timestamp.from(to));
        }
        if (taskCode != null && !taskCode.isBlank()) {
            where.append(" AND task_code = ?");
            args.add(taskCode.trim());
        }
        if (status != null && !status.isBlank()) {
            where.append(" AND status = ?");
            args.add(status.trim().toUpperCase());
        }
        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM cleanup_run" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<CleanupRun> items = jdbcTemplate.query(
            "SELECT id, task_code, started_at, finished_at, deleted_rows, status, safe_error_message "
                + "FROM cleanup_run" + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            ROW_MAPPER,
            pageArgs.toArray());
        return PageResponse.of(
            items,
            total == null ? 0 : total,
            params.page(),
            params.pageSize());
    }

    public List<Long> findExpiredIds(String table, Instant cutoff, int batchSize) {
        if (!CLEANUP_TABLES.contains(table)) {
            throw new IllegalArgumentException("Unsupported cleanup table");
        }
        int safeBatch = Math.max(1, Math.min(batchSize, 10_000));
        return jdbcTemplate.queryForList(
            "SELECT id FROM " + table + " WHERE created_at < ? ORDER BY id LIMIT ?",
            Long.class,
            Timestamp.from(cutoff),
            safeBatch);
    }

    public int deleteByIds(String table, List<Long> ids) {
        if (!CLEANUP_TABLES.contains(table) || ids.isEmpty()) {
            return 0;
        }
        String placeholders = ids.stream().map(id -> "?").collect(Collectors.joining(","));
        return jdbcTemplate.update(
            "DELETE FROM " + table + " WHERE id IN (" + placeholders + ")",
            ids.toArray());
    }

    public List<Long> findExpiredCleanupRunIds(Instant cutoff, int batchSize) {
        int safeBatch = Math.max(1, Math.min(batchSize, 10_000));
        return jdbcTemplate.queryForList(
            "SELECT id FROM cleanup_run WHERE started_at < ? ORDER BY id LIMIT ?",
            Long.class,
            Timestamp.from(cutoff),
            safeBatch);
    }

    public int deleteCleanupRunIds(List<Long> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        String placeholders = ids.stream().map(id -> "?").collect(Collectors.joining(","));
        return jdbcTemplate.update(
            "DELETE FROM cleanup_run WHERE id IN (" + placeholders + ")",
            ids.toArray());
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
