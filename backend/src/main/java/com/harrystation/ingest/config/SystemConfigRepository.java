package com.harrystation.ingest.config;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class SystemConfigRepository {

    private static final RowMapper<SystemConfigRow> ROW_MAPPER = (rs, rowNum) -> {
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        return new SystemConfigRow(
            rs.getString("config_key"),
            rs.getString("config_value"),
            rs.getString("value_type"),
            rs.getString("group_name"),
            rs.getString("description"),
            rs.getBoolean("restart_required"),
            rs.getLong("version"),
            rs.getString("updated_by"),
            updatedAt == null ? null : updatedAt.toInstant());
    };

    private final JdbcTemplate jdbcTemplate;

    public SystemConfigRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<SystemConfigRow> findAll() {
        return jdbcTemplate.query(
            "SELECT config_key, config_value, value_type, group_name, description, restart_required, "
                + "version, updated_by, updated_at FROM system_config",
            ROW_MAPPER);
    }

    public SystemConfigRow find(String key) {
        return jdbcTemplate.query(
                "SELECT config_key, config_value, value_type, group_name, description, restart_required, "
                    + "version, updated_by, updated_at FROM system_config WHERE config_key = ?",
                ROW_MAPPER,
                key)
            .stream()
            .findFirst()
            .orElse(null);
    }

    public void updateValue(String key, String value, String updatedBy) {
        jdbcTemplate.update(
            "UPDATE system_config SET config_value = ?, updated_by = ?, version = version + 1, "
                + "updated_at = CURRENT_TIMESTAMP WHERE config_key = ?",
            value,
            updatedBy,
            key);
    }

    public int updateValueIfVersion(
        String key,
        String value,
        String updatedBy,
        long expectedVersion
    ) {
        return jdbcTemplate.update(
            "UPDATE system_config SET config_value = ?, updated_by = ?, version = version + 1, "
                + "updated_at = CURRENT_TIMESTAMP WHERE config_key = ? AND version = ?",
            value,
            updatedBy,
            key,
            expectedVersion);
    }

    public long settingsVersion() {
        Long version = jdbcTemplate.queryForObject(
            "SELECT version FROM admin_settings_state WHERE id = 1",
            Long.class);
        return version == null ? 0L : version;
    }

    public long lockSettingsVersion() {
        Long version = jdbcTemplate.queryForObject(
            "SELECT version FROM admin_settings_state WHERE id = 1 FOR UPDATE",
            Long.class);
        return version == null ? 0L : version;
    }

    public int incrementSettingsVersion(long expectedVersion) {
        return jdbcTemplate.update(
            "UPDATE admin_settings_state SET version = version + 1 WHERE id = 1 AND version = ?",
            expectedVersion);
    }
}
