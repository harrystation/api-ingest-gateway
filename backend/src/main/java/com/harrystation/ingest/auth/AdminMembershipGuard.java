package com.harrystation.ingest.auth;

import com.harrystation.ingest.config.ConfigKeys;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Cross-instance database serialization for enabled-admin membership changes.
 *
 * <p>The lock target is a single stable row seeded by V2. Locking one shared
 * row before reading the enabled-admin count and changing a user's role or
 * enabled state makes the "last enabled ADMIN" check and the removal atomic
 * across application instances. We deliberately do not lock multiple user rows
 * or rely on a JVM monitor, so concurrent updates to different administrators
 * cannot deadlock and are not limited to one instance.</p>
 */
@Repository
public class AdminMembershipGuard {

    private final JdbcTemplate jdbcTemplate;

    public AdminMembershipGuard(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void lock() {
        List<String> locked = jdbcTemplate.query(
            "SELECT config_key FROM system_config WHERE config_key = ? FOR UPDATE",
            (rs, rowNum) -> rs.getString(1),
            ConfigKeys.AUTH_REGISTRATION_ENABLED);
        if (locked.isEmpty()) {
            throw new IllegalStateException("Admin membership guard row is missing");
        }
    }
}
