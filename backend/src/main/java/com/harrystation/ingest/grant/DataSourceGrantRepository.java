package com.harrystation.ingest.grant;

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
public class DataSourceGrantRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, user_id, data_source_id, allowed_tables_json, allowed_operations_json, "
            + "allow_table_info, version, revoked_at, created_at, updated_at FROM data_source_grant";

    private static final RowMapper<DataSourceGrantRecord> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp revokedAt = rs.getTimestamp("revoked_at");
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new DataSourceGrantRecord(
            rs.getLong("id"),
            rs.getLong("user_id"),
            rs.getLong("data_source_id"),
            rs.getString("allowed_tables_json"),
            rs.getString("allowed_operations_json"),
            rs.getBoolean("allow_table_info"),
            rs.getLong("version"),
            revokedAt == null ? null : revokedAt.toInstant(),
            createdAt == null ? null : createdAt.toInstant(),
            updatedAt == null ? null : updatedAt.toInstant());
    };

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "id");
        SORT_COLUMNS.put("createdAt", "created_at");
        SORT_COLUMNS.put("updatedAt", "updated_at");
    }

    private final JdbcTemplate jdbcTemplate;

    public DataSourceGrantRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public PageResponse<DataSourceGrantRecord> page(
        long userId,
        String status,
        int page,
        int pageSize,
        String sort,
        String direction
    ) {
        PageParams params = PageParams.of(
            page,
            pageSize,
            sort,
            direction,
            SORT_COLUMNS.keySet(),
            "id",
            "desc");
        StringBuilder where = new StringBuilder(" WHERE user_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if ("active".equals(status)) {
            where.append(" AND revoked_at IS NULL");
        } else if ("revoked".equals(status)) {
            where.append(" AND revoked_at IS NOT NULL");
        }
        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM data_source_grant" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<DataSourceGrantRecord> items = jdbcTemplate.query(
            SELECT_COLUMNS + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            ROW_MAPPER,
            pageArgs.toArray());
        return PageResponse.of(
            items,
            total == null ? 0 : total,
            params.page(),
            params.pageSize());
    }

    public List<DataSourceGrantRecord> findActiveCurrentByUser(long userId) {
        return jdbcTemplate.query(
            SELECT_COLUMNS + " WHERE user_id = ? AND revoked_at IS NULL "
                + "AND id IN (SELECT grant_id FROM data_source_grant_current WHERE user_id = ?) "
                + "AND data_source_id IN (SELECT id FROM data_source WHERE enabled = TRUE) "
                + "ORDER BY data_source_id, id",
            ROW_MAPPER,
            userId,
            userId);
    }

    public Optional<DataSourceGrantRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ?", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<DataSourceGrantRecord> findByIdForUpdate(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ? FOR UPDATE", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<Long> findCurrentGrantId(long userId, long dataSourceId) {
        return jdbcTemplate.query(
                "SELECT grant_id FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ?",
                (rs, rowNum) -> rs.getLong(1),
                userId,
                dataSourceId)
            .stream()
            .findFirst();
    }

    public Optional<Long> findCurrentGrantIdForUpdate(long userId, long dataSourceId) {
        return jdbcTemplate.query(
                "SELECT grant_id FROM data_source_grant_current "
                    + "WHERE user_id = ? AND data_source_id = ? FOR UPDATE",
                (rs, rowNum) -> rs.getLong(1),
                userId,
                dataSourceId)
            .stream()
            .findFirst();
    }

    public long insert(DataSourceGrantRecord record) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO data_source_grant (user_id, data_source_id, allowed_tables_json, "
                    + "allowed_operations_json, allow_table_info, version) "
                    + "VALUES (?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, record.userId());
            ps.setLong(2, record.dataSourceId());
            ps.setString(3, record.allowedTablesJson());
            ps.setString(4, record.allowedOperationsJson());
            ps.setBoolean(5, record.allowTableInfo());
            ps.setLong(6, record.version());
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public int update(
        long id,
        String allowedTablesJson,
        String allowedOperationsJson,
        boolean allowTableInfo,
        long expectedVersion
    ) {
        return jdbcTemplate.update(
            "UPDATE data_source_grant SET allowed_tables_json = ?, allowed_operations_json = ?, "
                + "allow_table_info = ?, version = version + 1, updated_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND version = ? AND revoked_at IS NULL",
            allowedTablesJson,
            allowedOperationsJson,
            allowTableInfo,
            id,
            expectedVersion);
    }

    public int revoke(long id, long expectedVersion) {
        return jdbcTemplate.update(
            "UPDATE data_source_grant SET revoked_at = CURRENT_TIMESTAMP, version = version + 1, "
                + "updated_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND version = ? AND revoked_at IS NULL",
            id,
            expectedVersion);
    }

    public int insertCurrent(long userId, long dataSourceId, long grantId) {
        return jdbcTemplate.update(
            "INSERT INTO data_source_grant_current (user_id, data_source_id, grant_id) VALUES (?, ?, ?)",
            userId,
            dataSourceId,
            grantId);
    }

    public int deleteCurrent(long userId, long dataSourceId, long grantId) {
        return jdbcTemplate.update(
            "DELETE FROM data_source_grant_current WHERE user_id = ? AND data_source_id = ? AND grant_id = ?",
            userId,
            dataSourceId,
            grantId);
    }
}
