package com.harrystation.ingest.token;

import com.harrystation.ingest.common.GeneratedKeys;
import com.harrystation.ingest.common.PageParams;
import com.harrystation.ingest.common.PageResponse;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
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
public class ApiTokenRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, name, data_source_id, input_plugin_code, token_hash, token_prefix, "
            + "allowed_tables_json, allowed_operations_json, enabled, expires_at, revoked_at, "
            + "last_used_at, created_at, updated_at, owner_type, owner_user_id, grant_id, "
            + "grant_version, allow_table_info FROM api_token";

    private static final RowMapper<ApiTokenRecord> ROW_MAPPER = (rs, rowNum) -> new ApiTokenRecord(
        rs.getLong("id"),
        rs.getString("name"),
        rs.getLong("data_source_id"),
        rs.getString("input_plugin_code"),
        rs.getString("token_hash"),
        rs.getString("token_prefix"),
        rs.getString("allowed_tables_json"),
        rs.getString("allowed_operations_json"),
        rs.getBoolean("enabled"),
        toInstant(rs.getTimestamp("expires_at")),
        toInstant(rs.getTimestamp("revoked_at")),
        toInstant(rs.getTimestamp("last_used_at")),
        toInstant(rs.getTimestamp("created_at")),
        toInstant(rs.getTimestamp("updated_at")),
        rs.getString("owner_type"),
        nullableLong(rs, "owner_user_id"),
        nullableLong(rs, "grant_id"),
        nullableLong(rs, "grant_version"),
        rs.getBoolean("allow_table_info"));

    private static final Map<String, String> SORT_COLUMNS = new LinkedHashMap<>();

    static {
        SORT_COLUMNS.put("id", "id");
        SORT_COLUMNS.put("name", "name");
        SORT_COLUMNS.put("createdAt", "created_at");
        SORT_COLUMNS.put("updatedAt", "updated_at");
    }

    private final JdbcTemplate jdbcTemplate;

    public ApiTokenRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<ApiTokenRecord> findAll() {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id NOT IN (SELECT token_id FROM api_token_archive) ORDER BY id DESC", ROW_MAPPER);
    }

    public PageResponse<ApiTokenRecord> page(
        int page,
        int pageSize,
        String sort,
        String direction,
        String name,
        Long dataSourceId,
        Boolean enabled,
        Boolean revoked
    ) {
        return page(page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, null);
    }

    public PageResponse<ApiTokenRecord> page(int page, int pageSize, String sort, String direction,
        String name, Long dataSourceId, Boolean enabled, Boolean revoked, String status) {
        return page(page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, status, null, null);
    }

    public PageResponse<ApiTokenRecord> pageForUser(long userId, int page, int pageSize, String sort, String direction,
        String name, Long dataSourceId, Boolean enabled, Boolean revoked, String status) {
        return page(page, pageSize, sort, direction, name, dataSourceId, enabled, revoked, status, "USER", userId);
    }

    public PageResponse<ApiTokenRecord> page(int page, int pageSize, String sort, String direction,
        String name, Long dataSourceId, Boolean enabled, Boolean revoked, String status,
        String ownerType, Long ownerUserId) {
        if (status != null && !java.util.Set.of("active", "revoked", "all").contains(status)) {
            throw new com.harrystation.ingest.common.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR", "未知Token状态筛选");
        }
        if (ownerType != null && !java.util.Set.of("ADMIN", "USER").contains(ownerType)) {
            throw new com.harrystation.ingest.common.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR", "归属类型只能是 ADMIN 或 USER");
        }
        PageParams params = PageParams.of(
            page,
            pageSize,
            sort,
            direction,
            SORT_COLUMNS.keySet(),
            "id",
            "desc");
        StringBuilder where = new StringBuilder(" WHERE id NOT IN (SELECT token_id FROM api_token_archive)");
        if ("active".equals(status)) where.append(" AND enabled = TRUE AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP)");
        if ("revoked".equals(status)) where.append(" AND revoked_at IS NOT NULL");
        List<Object> args = new ArrayList<>();
        if (name != null && !name.isBlank()) {
            where.append(" AND name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        if (dataSourceId != null) {
            where.append(" AND data_source_id = ?");
            args.add(dataSourceId);
        }
        if (enabled != null) {
            where.append(" AND enabled = ?");
            args.add(enabled);
        }
        if (revoked != null) {
            where.append(revoked ? " AND revoked_at IS NOT NULL" : " AND revoked_at IS NULL");
        }
        if (ownerType != null) {
            where.append(" AND owner_type = ?");
            args.add(ownerType);
        }
        if (ownerUserId != null) {
            where.append(" AND owner_user_id = ?");
            args.add(ownerUserId);
        }
        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM api_token" + where,
            Long.class,
            args.toArray());
        String order = params.orderBy(SORT_COLUMNS.get(params.sort()));
        if (!"id".equals(params.sort())) {
            order += ", id " + ("asc".equals(params.direction()) ? "ASC" : "DESC");
        }
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(params.pageSize());
        pageArgs.add(params.offset());
        List<ApiTokenRecord> items = jdbcTemplate.query(
            SELECT_COLUMNS + where + " ORDER BY " + order + " LIMIT ? OFFSET ?",
            ROW_MAPPER,
            pageArgs.toArray());
        return PageResponse.of(
            items,
            total == null ? 0 : total,
            params.page(),
            params.pageSize());
    }

    public Optional<ApiTokenRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ? AND id NOT IN (SELECT token_id FROM api_token_archive)", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<ApiTokenRecord> findByIdForUpdate(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ? AND id NOT IN (SELECT token_id FROM api_token_archive) FOR UPDATE", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<ApiTokenRecord> findByIdForUser(long userId, long id) {
        return jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE id = ? AND owner_type = 'USER' AND owner_user_id = ? "
                    + "AND id NOT IN (SELECT token_id FROM api_token_archive)",
                ROW_MAPPER,
                id,
                userId)
            .stream()
            .findFirst();
    }

    public Optional<ApiTokenRecord> findByIdForUpdateForUser(long userId, long id) {
        return jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE id = ? AND owner_type = 'USER' AND owner_user_id = ? "
                    + "AND id NOT IN (SELECT token_id FROM api_token_archive) FOR UPDATE",
                ROW_MAPPER,
                id,
                userId)
            .stream()
            .findFirst();
    }

    public Optional<ApiTokenRecord> findByTokenHash(String tokenHash) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE token_hash = ?", ROW_MAPPER, tokenHash)
            .stream()
            .findFirst();
    }

    public long insert(ApiTokenRecord record) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                    + "allowed_tables_json, allowed_operations_json, enabled, expires_at, updated_at, "
                    + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, record.name());
            ps.setLong(2, record.dataSourceId());
            ps.setString(3, record.inputPluginCode());
            ps.setString(4, record.tokenHash());
            ps.setString(5, record.tokenPrefix());
            ps.setString(6, record.allowedTablesJson());
            ps.setString(7, record.allowedOperationsJson());
            ps.setBoolean(8, record.enabled());
            if (record.expiresAt() == null) {
                ps.setTimestamp(9, null);
            } else {
                ps.setTimestamp(9, Timestamp.from(record.expiresAt()));
            }
            ps.setString(10, record.ownerType());
            ps.setObject(11, record.ownerUserId());
            ps.setObject(12, record.grantId());
            ps.setObject(13, record.grantVersion());
            ps.setBoolean(14, record.allowTableInfo());
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public int update(ApiTokenRecord record) {
        return jdbcTemplate.update(
            "UPDATE api_token SET name = ?, data_source_id = ?, input_plugin_code = ?, "
                + "allowed_tables_json = ?, allowed_operations_json = ?, allow_table_info = ?, enabled = ?, "
                + "expires_at = ?, updated_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND id NOT IN (SELECT token_id FROM api_token_archive)",
            record.name(),
            record.dataSourceId(),
            record.inputPluginCode(),
            record.allowedTablesJson(),
            record.allowedOperationsJson(),
            record.allowTableInfo(),
            record.enabled(),
            record.expiresAt() == null ? null : Timestamp.from(record.expiresAt()),
            record.id());
    }

    public int revoke(long id) {
        return jdbcTemplate.update(
            "UPDATE api_token SET revoked_at = CURRENT_TIMESTAMP, enabled = FALSE, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = ? AND revoked_at IS NULL",
            id);
    }

    public int revokeUserTokensByGrant(long grantId) {
        return jdbcTemplate.update(
            "UPDATE api_token SET revoked_at = CURRENT_TIMESTAMP, enabled = FALSE, "
                + "updated_at = CURRENT_TIMESTAMP "
                + "WHERE grant_id = ? AND owner_type = 'USER' AND revoked_at IS NULL",
            grantId);
    }

    public int revokeUserTokensByOwner(long ownerUserId) {
        return jdbcTemplate.update(
            "UPDATE api_token SET revoked_at = CURRENT_TIMESTAMP, enabled = FALSE, "
                + "updated_at = CURRENT_TIMESTAMP "
                + "WHERE owner_user_id = ? AND owner_type = 'USER' AND revoked_at IS NULL",
            ownerUserId);
    }

    public void archive(long id) {
        try {
            jdbcTemplate.update("INSERT INTO api_token_archive(token_id) VALUES (?)", id);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new com.harrystation.ingest.common.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                "TOKEN_ALREADY_DELETED", "Token已被其他操作删除");
        }
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
