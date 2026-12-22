package com.harrystation.ingest.driver;

import com.harrystation.ingest.common.GeneratedKeys;
import com.harrystation.ingest.common.PageParams;
import com.harrystation.ingest.common.PageResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcDriverRepository {

    private static final String SELECT_COLUMNS =
        "SELECT d.id, d.code, d.name, d.driver_class, d.jar_file_id, f.original_name AS jar_original_name, "
            + "f.stored_path AS jar_stored_path, f.size_bytes AS jar_size_bytes, f.sha256 AS jar_sha256, "
            + "d.version_label, d.builtin, d.enabled, d.lifecycle_status, d.created_at, d.updated_at "
            + "FROM jdbc_driver d LEFT JOIN plugin_file f ON f.id = d.jar_file_id";

    private static final RowMapper<JdbcDriverRecord> ROW_MAPPER = (rs, rowNum) -> {
        long jarFileId = rs.getLong("jar_file_id");
        Long nullableJarFileId = rs.wasNull() ? null : jarFileId;
        long jarSize = rs.getLong("jar_size_bytes");
        Long nullableJarSize = rs.wasNull() ? null : jarSize;
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new JdbcDriverRecord(
            rs.getLong("id"),
            rs.getString("code"),
            rs.getString("name"),
            rs.getString("driver_class"),
            nullableJarFileId,
            rs.getString("jar_original_name"),
            rs.getString("jar_stored_path"),
            nullableJarSize,
            rs.getString("jar_sha256"),
            rs.getString("version_label"),
            rs.getBoolean("builtin"),
            rs.getBoolean("enabled"),
            rs.getString("lifecycle_status"),
            createdAt == null ? null : createdAt.toInstant(),
            updatedAt == null ? null : updatedAt.toInstant());
    };

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "d.id");
        SORT_COLUMNS.put("code", "d.code");
        SORT_COLUMNS.put("name", "d.name");
        SORT_COLUMNS.put("enabled", "d.enabled");
    }

    private final JdbcTemplate jdbcTemplate;

    public JdbcDriverRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<JdbcDriverRecord> findAll() {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " ORDER BY d.builtin DESC, d.code",
            ROW_MAPPER);
    }

    public PageResponse<JdbcDriverRecord> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String code,
        String name,
        Boolean enabled
    ) {
        PageParams params = PageParams.of(
            page,
            pageSize,
            sort,
            direction,
            SORT_COLUMNS.keySet(),
            "id",
            "asc");
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (code != null && !code.isBlank()) {
            where.append(" AND d.code LIKE ?");
            args.add("%" + code.trim() + "%");
        }
        if (name != null && !name.isBlank()) {
            where.append(" AND d.name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        if (enabled != null) {
            where.append(" AND d.enabled = ?");
            args.add(enabled);
        }
        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM jdbc_driver d" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", d.id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<JdbcDriverRecord> items = jdbcTemplate.query(
            SELECT_COLUMNS + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            ROW_MAPPER,
            pageArgs.toArray());
        return PageResponse.of(
            items,
            total == null ? 0 : total,
            params.page(),
            params.pageSize());
    }

    public Optional<JdbcDriverRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE d.id = ?", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<JdbcDriverRecord> findByCode(String code) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE d.code = ?", ROW_MAPPER, code)
            .stream()
            .findFirst();
    }

    public long insert(
        String code,
        String name,
        String driverClass,
        Long jarFileId,
        String versionLabel
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO jdbc_driver (code, name, driver_class, jar_file_id, version_label, builtin, "
                    + "enabled, lifecycle_status) VALUES (?, ?, ?, ?, ?, FALSE, TRUE, 'ACTIVE')",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, code);
            ps.setString(2, name);
            ps.setString(3, driverClass);
            if (jarFileId == null) {
                ps.setNull(4, java.sql.Types.BIGINT);
            } else {
                ps.setLong(4, jarFileId);
            }
            ps.setString(5, versionLabel);
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public void updateNameAndEnabled(long id, String name, boolean enabled) {
        jdbcTemplate.update(
            "UPDATE jdbc_driver SET name = ?, enabled = ?, lifecycle_status = ?, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            name,
            enabled,
            enabled ? "ACTIVE" : "DISABLED",
            id);
    }

    public int deleteById(long id) {
        return jdbcTemplate.update("DELETE FROM jdbc_driver WHERE id = ?", id);
    }
}
