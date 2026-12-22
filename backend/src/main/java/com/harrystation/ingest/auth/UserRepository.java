package com.harrystation.ingest.auth;

import com.harrystation.ingest.common.GeneratedKeys;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private static final String SELECT_COLUMNS =
        "SELECT id, username, password_hash, role, enabled, token_version, must_change_password, "
            + "created_at, updated_at FROM sys_user";

    private static final RowMapper<UserRecord> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp createdAt = rs.getTimestamp("created_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new UserRecord(
            rs.getLong("id"),
            rs.getString("username"),
            rs.getString("password_hash"),
            rs.getString("role"),
            rs.getBoolean("enabled"),
            rs.getInt("token_version"),
            rs.getBoolean("must_change_password"),
            createdAt == null ? null : createdAt.toInstant(),
            updatedAt == null ? null : updatedAt.toInstant());
    };

    private final JdbcTemplate jdbcTemplate;

    public UserRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<UserRecord> findAll() {
        return jdbcTemplate.query(SELECT_COLUMNS + " ORDER BY id", ROW_MAPPER);
    }

    public Optional<UserRecord> findById(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ?", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<UserRecord> findByUsername(String username) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE username = ?", ROW_MAPPER, username)
            .stream()
            .findFirst();
    }

    public Optional<UserRecord> findByIdForUpdate(long id) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE id = ? FOR UPDATE", ROW_MAPPER, id)
            .stream()
            .findFirst();
    }

    public Optional<UserRecord> findByUsernameForUpdate(String username) {
        return jdbcTemplate.query(SELECT_COLUMNS + " WHERE username = ? FOR UPDATE", ROW_MAPPER, username)
            .stream()
            .findFirst();
    }

    public long insert(
        String username,
        String passwordHash,
        String role,
        boolean enabled,
        boolean mustChangePassword
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO sys_user (username, password_hash, role, enabled, token_version, "
                    + "must_change_password, updated_at) VALUES (?, ?, ?, ?, 0, ?, CURRENT_TIMESTAMP)",
                Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, username);
            ps.setString(2, passwordHash);
            ps.setString(3, role);
            ps.setBoolean(4, enabled);
            ps.setBoolean(5, mustChangePassword);
            return ps;
        }, keyHolder);
        return GeneratedKeys.requireLongId(keyHolder);
    }

    public void updatePassword(long id, String passwordHash, boolean mustChangePassword) {
        jdbcTemplate.update(
            "UPDATE sys_user SET password_hash = ?, must_change_password = ?, "
                + "token_version = token_version + 1, updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            passwordHash,
            mustChangePassword,
            id);
    }

    public void updateEnabled(long id, boolean enabled) {
        jdbcTemplate.update(
            "UPDATE sys_user SET enabled = ?, token_version = token_version + 1, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            enabled,
            id);
    }

    public void updateRole(long id, String role) {
        jdbcTemplate.update(
            "UPDATE sys_user SET role = ?, token_version = token_version + 1, "
                + "updated_at = CURRENT_TIMESTAMP WHERE id = ?",
            role,
            id);
    }

    public int countEnabledAdmins() {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN' AND enabled = TRUE",
            Integer.class);
        return count == null ? 0 : count;
    }
}
