package com.harrystation.ingest.grant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;

class DataSourceGrantMigrationTests {

    @Test
    void v6ToV7BackfillsCapabilitiesAndCreatesGrantTablesWithoutChangingLegacyRows() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String url = "jdbc:h2:mem:grant_migration_" + suffix + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .target("6")
            .load()
            .migrate();
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO data_source (name, db_type, jdbc_url) "
                + "VALUES ('legacy-v6', 'h2', 'jdbc:h2:mem:legacy')");
            statement.execute("INSERT INTO sys_user (username, password_hash) VALUES ('grant-migration-user', 'hash')");
            statement.execute("INSERT INTO api_token (name, data_source_id, token_hash, token_prefix, "
                + "allowed_tables_json, allowed_operations_json) "
                + "VALUES ('legacy-token', 1, '" + "a".repeat(64) + "', 'igt_', '[]', '[\"INSERT\"]')");
        }

        Flyway latest = Flyway.configure()
            .dataSource(url, "sa", "")
            .locations("classpath:db/migration")
            .target("7")
            .load();
        MigrateResult result = latest.migrate();
        assertEquals(1, result.migrationsExecuted);
        assertEquals("7", latest.info().current().getVersion().getVersion());

        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet dataSource = statement.executeQuery(
                 "SELECT allowed_operations_json, allow_table_info FROM data_source WHERE name = 'legacy-v6'")) {
            assertTrue(dataSource.next());
            assertEquals("[\"INSERT\",\"SELECT\",\"UPDATE\",\"DELETE\"]",
                dataSource.getString("allowed_operations_json"));
            assertFalse(dataSource.getBoolean("allow_table_info"));
        }
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet token = statement.executeQuery(
                 "SELECT COUNT(*) FROM api_token WHERE name = 'legacy-token'")) {
            assertTrue(token.next());
            assertEquals(1, token.getInt(1));
        }
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             PreparedStatement grant = connection.prepareStatement(
                 "INSERT INTO data_source_grant (user_id, data_source_id, allowed_tables_json, "
                     + "allowed_operations_json, allow_table_info, version) VALUES (1, 1, ?, '[]', TRUE, 0)");
             PreparedStatement current = connection.prepareStatement(
                 "INSERT INTO data_source_grant_current (user_id, data_source_id, grant_id) VALUES (1, 1, 1)")) {
            grant.setString(1, "[{\"catalog\":null,\"schema\":null,\"table\":\"LEGACY\"}]");
            grant.executeUpdate();
            current.executeUpdate();
        }
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet current = statement.executeQuery(
                 "SELECT COUNT(*) FROM data_source_grant_current WHERE user_id = 1 AND data_source_id = 1")) {
            assertTrue(current.next());
            assertEquals(1, current.getInt(1));
        }
    }
}
