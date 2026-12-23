package com.harrystation.ingest.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class UserTokenMigrationTests {

    @Test
    void v7ToV8BackfillsLegacyTokensAndEnforcesOwnerShapeAndGrantIdentity() {
        String url = "jdbc:h2:mem:user_token_migration_" + UUID.randomUUID().toString().replace("-", "")
            + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl(url);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .target("7")
            .load()
            .migrate();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update(
            "INSERT INTO sys_user (username, password_hash, role, enabled, must_change_password) "
                + "VALUES ('legacy-owner', 'hash', 'USER', TRUE, FALSE)");
        jdbc.update(
            "INSERT INTO sys_user (username, password_hash, role, enabled, must_change_password) "
                + "VALUES ('legacy-other', 'hash', 'USER', TRUE, FALSE)");
        jdbc.update(
            "INSERT INTO data_source (name, db_type, jdbc_url, username, password_cipher, enabled, allow_table_info) "
                + "VALUES ('legacy-ds', 'h2', 'jdbc:h2:mem:unused', 'sa', '', TRUE, TRUE)");
        long ownerId = jdbc.queryForObject(
            "SELECT id FROM sys_user WHERE username = 'legacy-owner'", Long.class);
        long otherId = jdbc.queryForObject(
            "SELECT id FROM sys_user WHERE username = 'legacy-other'", Long.class);
        long dataSourceId = jdbc.queryForObject(
            "SELECT id FROM data_source WHERE name = 'legacy-ds'", Long.class);
        jdbc.update(
            "INSERT INTO data_source_grant (user_id, data_source_id, allowed_tables_json, "
                + "allowed_operations_json, allow_table_info, version) "
                + "VALUES (?, ?, '[\"H2_LEGACY\"]', '[\"INSERT\"]', TRUE, 0)",
            ownerId, dataSourceId);
        long grantId = jdbc.queryForObject(
            "SELECT id FROM data_source_grant WHERE user_id = ?", Long.class, ownerId);
        jdbc.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, expires_at, created_at, updated_at) "
                + "VALUES ('legacy-token', ?, 'json', ?, 'igt_legacy', '[\"H2_LEGACY\"]', "
                + "'[\"INSERT\",\"SELECT\"]', TRUE, NULL, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
            dataSourceId, "a".repeat(64));
        long legacyId = jdbc.queryForObject(
            "SELECT id FROM api_token WHERE name = 'legacy-token'", Long.class);

        Flyway v8 = Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load();
        assertEquals(1, v8.migrate().migrationsExecuted);
        assertEquals("8", v8.info().current().getVersion().getVersion());
        assertEquals("ADMIN", jdbc.queryForObject(
            "SELECT owner_type FROM api_token WHERE id = ?", String.class, legacyId));
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM api_token WHERE id = ? AND owner_user_id IS NULL "
                + "AND grant_id IS NULL AND grant_version IS NULL AND allow_table_info = FALSE",
            Integer.class, legacyId));
        assertEquals("[\"INSERT\",\"SELECT\"]", jdbc.queryForObject(
            "SELECT allowed_operations_json FROM api_token WHERE id = ?", String.class, legacyId));

        jdbc.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('user-token', ?, 'json', ?, 'igt_user', '[\"H2_LEGACY\"]', '[\"INSERT\"]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'USER', ?, ?, 0, TRUE)",
            dataSourceId, "b".repeat(64), ownerId, grantId);
        assertEquals(1, jdbc.queryForObject(
            "SELECT COUNT(*) FROM api_token WHERE name = 'user-token' AND owner_user_id = ? AND grant_id = ?",
            Integer.class, ownerId, grantId));

        assertThrows(DataAccessException.class, () -> jdbc.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('bad-admin-shape', ?, 'json', ?, 'igt_bad1', '[\"X\"]', '[\"INSERT\"]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'ADMIN', ?, NULL, NULL, FALSE)",
            dataSourceId, "c".repeat(64), ownerId));
        assertThrows(DataAccessException.class, () -> jdbc.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('bad-grant-owner', ?, 'json', ?, 'igt_bad2', '[\"X\"]', '[\"INSERT\"]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'USER', ?, ?, 0, FALSE)",
            dataSourceId, "d".repeat(64), otherId, grantId));
        assertThrows(DataAccessException.class, () -> jdbc.update(
            "INSERT INTO api_token (name, data_source_id, input_plugin_code, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json, enabled, created_at, updated_at, "
                + "owner_type, owner_user_id, grant_id, grant_version, allow_table_info) "
                + "VALUES ('bad-capability', ?, 'json', ?, 'igt_bad3', '[\"X\"]', '[]', "
                + "TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'ADMIN', NULL, NULL, NULL, FALSE)",
            dataSourceId, "e".repeat(64)));
    }
}
