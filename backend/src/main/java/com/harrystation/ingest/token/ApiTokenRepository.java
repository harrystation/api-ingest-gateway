package com.harrystation.ingest.token;

import com.harrystation.ingest.common.GeneratedKeys;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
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
            + "last_used_at, created_at, updated_at FROM api_token";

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
        toInstant(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public ApiTokenRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<ApiTokenRecord> findAll() {
        return jdbcTemplate.query(SELECT_COLUMNS + " ORDER BY id DESC", ROW_MAPPER);
    }

    public Optional<ApiTokenRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ?", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<ApiTokenRecord> findByIdForUpdate(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ? FOR UPDATE", ROW_MAPPER, id)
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
                    + "allowed_tables_json, allowed_operations_json, enabled, expires_at, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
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
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public int update(ApiTokenRecord record) {
        return jdbcTemplate.update(
            "UPDATE api_token SET name = ?, data_source_id = ?, input_plugin_code = ?, "
                + "allowed_tables_json = ?, allowed_operations_json = ?, enabled = ?, expires_at = ?, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            record.name(),
            record.dataSourceId(),
            record.inputPluginCode(),
            record.allowedTablesJson(),
            record.allowedOperationsJson(),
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

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
