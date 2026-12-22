package com.harrystation.ingest.auth;

import com.harrystation.ingest.common.GeneratedKeys;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class RefreshTokenRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, user_id, token_hash, family_id, expires_at, consumed_at, revoked_at, created_at "
            + "FROM user_refresh_token";

    private static final RowMapper<RefreshTokenRecord> ROW_MAPPER = (rs, rowNum) -> new RefreshTokenRecord(
        rs.getLong("id"),
        rs.getLong("user_id"),
        rs.getString("token_hash"),
        rs.getString("family_id"),
        toInstant(rs.getTimestamp("expires_at")),
        toInstant(rs.getTimestamp("consumed_at")),
        toInstant(rs.getTimestamp("revoked_at")),
        toInstant(rs.getTimestamp("created_at")));

    private final JdbcTemplate jdbcTemplate;

    public RefreshTokenRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public long insert(long userId, String tokenHash, String familyId, Instant expiresAt) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO user_refresh_token (user_id, token_hash, family_id, expires_at) "
                    + "VALUES (?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, tokenHash);
            ps.setString(3, familyId);
            ps.setTimestamp(4, Timestamp.from(expiresAt));
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public Optional<RefreshTokenRecord> findByTokenHash(String tokenHash) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE token_hash = ?", ROW_MAPPER, tokenHash)
            .stream()
            .findFirst();
    }

    public Optional<RefreshTokenRecord> findByTokenHashForUpdate(String tokenHash) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE token_hash = ? FOR UPDATE", ROW_MAPPER, tokenHash)
            .stream()
            .findFirst();
    }

    public boolean consume(long id) {
        return jdbcTemplate.update(
            "UPDATE user_refresh_token SET consumed_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at > CURRENT_TIMESTAMP",
            id) == 1;
    }

    public void revokeById(long id) {
        jdbcTemplate.update(
            "UPDATE user_refresh_token SET revoked_at = CURRENT_TIMESTAMP "
                + "WHERE id = ? AND revoked_at IS NULL",
            id);
    }

    public void revokeFamily(String familyId) {
        jdbcTemplate.update(
            "UPDATE user_refresh_token SET revoked_at = CURRENT_TIMESTAMP "
                + "WHERE family_id = ? AND revoked_at IS NULL",
            familyId);
    }

    public boolean familyHasRevokedToken(String familyId) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM user_refresh_token WHERE family_id = ? AND revoked_at IS NOT NULL",
            Integer.class,
            familyId);
        return count != null && count > 0;
    }

    public void revokeAllForUser(long userId) {
        jdbcTemplate.update(
            "UPDATE user_refresh_token SET revoked_at = CURRENT_TIMESTAMP "
                + "WHERE user_id = ? AND revoked_at IS NULL",
            userId);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
