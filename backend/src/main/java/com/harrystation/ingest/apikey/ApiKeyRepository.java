package com.harrystation.ingest.apikey;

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
public class ApiKeyRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, name, data_source_id, key_hash, key_prefix, allowed_tables, enabled, created_at, updated_at FROM api_key";

    private static final RowMapper<ApiKeyRecord> ROW_MAPPER = (rs, rowNum) -> new ApiKeyRecord(
        rs.getLong("id"),
        rs.getString("name"),
        rs.getLong("data_source_id"),
        rs.getString("key_hash"),
        rs.getString("key_prefix"),
        rs.getString("allowed_tables"),
        rs.getBoolean("enabled"),
        toInstant(rs.getTimestamp("created_at")),
        toInstant(rs.getTimestamp("updated_at"))
    );

    private final JdbcTemplate jdbcTemplate;

    public ApiKeyRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<ApiKeyRecord> findAll() {
        return jdbcTemplate.query(SELECT_COLUMNS + " ORDER BY id DESC", ROW_MAPPER);
    }

    public Optional<ApiKeyRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ?", ROW_MAPPER, id).stream().findFirst();
    }

    public Optional<ApiKeyRecord> findByKeyHash(String keyHash) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE key_hash = ?", ROW_MAPPER, keyHash).stream().findFirst();
    }

    public long insert(ApiKeyRecord record) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO api_key (name, data_source_id, key_hash, key_prefix, allowed_tables, enabled, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, record.name());
            ps.setLong(2, record.dataSourceId());
            ps.setString(3, record.keyHash());
            ps.setString(4, record.keyPrefix());
            ps.setString(5, record.allowedTables());
            ps.setBoolean(6, record.enabled());
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public void update(ApiKeyRecord record) {
        jdbcTemplate.update(
            "UPDATE api_key SET name = ?, allowed_tables = ?, enabled = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            record.name(),
            record.allowedTables(),
            record.enabled(),
            record.id());
    }

    public int deleteById(long id) {
        return jdbcTemplate.update("DELETE FROM api_key WHERE id = ?", id);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
