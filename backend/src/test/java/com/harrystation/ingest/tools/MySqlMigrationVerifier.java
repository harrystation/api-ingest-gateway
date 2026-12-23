package com.harrystation.ingest.tools;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

public class MySqlMigrationVerifier {
    private static final String MIGRATIONS = "filesystem:src/main/resources/db/migration";

    public static void main(String[] args) throws Exception {
        String host = requireEnv("MYSQL_HOST");
        String port = requireEnv("MYSQL_PORT");
        String user = requireEnv("MYSQL_USER");
        String password = requireEnv("MYSQL_PASSWORD");
        String serverUrl = "jdbc:mysql://" + host + ":" + port
            + "/?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String emptySchema = "ingest_mig_empty_" + suffix;
        String upgradeSchema = "ingest_mig_upgrade_" + suffix;
        boolean createdEmpty = false;
        boolean createdUpgrade = false;
        try (Connection server = DriverManager.getConnection(serverUrl, user, password)) {
            try (Statement statement = server.createStatement()) {
                statement.execute("CREATE DATABASE `" + emptySchema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                createdEmpty = true;
                statement.execute("CREATE DATABASE `" + upgradeSchema + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
                createdUpgrade = true;
            }
            System.out.println("server=" + one(server, "SELECT VERSION()"));
            System.out.println("current_user=" + one(server, "SELECT CURRENT_USER()"));
            checkEmptyMigration(user, password, host, port, emptySchema);
            checkUpgradeMigration(user, password, host, port, upgradeSchema);
            System.out.println("RESULT=PASS");
        } finally {
            try (Connection server = DriverManager.getConnection(serverUrl, user, password);
                 Statement statement = server.createStatement()) {
                if (createdEmpty) {
                    statement.execute("DROP DATABASE IF EXISTS `" + emptySchema + "`");
                }
                if (createdUpgrade) {
                    statement.execute("DROP DATABASE IF EXISTS `" + upgradeSchema + "`");
                }
            }
        }
    }

    private static void checkEmptyMigration(
        String user, String password, String host, String port, String schema
    ) throws Exception {
        String url = jdbcUrl(host, port, schema);
        Flyway flyway = Flyway.configure()
            .dataSource(url, user, password)
            .locations(MIGRATIONS)
            .load();
        MigrateResult first = flyway.migrate();
        require(first.migrationsExecuted == 8, "empty schema should execute V1 through V8");
        require("8".equals(flyway.info().current().getVersion().getVersion()), "empty schema should be at V8");

        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            require(oneInt(connection, "SELECT COUNT(*) FROM jdbc_driver WHERE builtin = TRUE") == 3, "builtin drivers");
            require(oneInt(connection, "SELECT COUNT(*) FROM system_config") == 31, "system config seed");
            require(oneInt(connection,
                "SELECT COUNT(*) FROM system_config WHERE config_key = 'cleanup.schedule'") == 1,
                "cleanup schedule seed");
            require(oneInt(connection, "SELECT COUNT(*) FROM data_source") == 0, "empty data_source");
            require(oneInt(connection,
                "SELECT COUNT(*) FROM admin_settings_state WHERE id = 1 AND version = 0") == 1,
                "settings state seed");
            requireV5Indexes(connection);
            require(oneInt(connection, "SELECT COUNT(*) FROM api_token") == 0, "empty api_token");
            requireV8TokenIndexes(connection);
            require(oneInt(connection, "SELECT COUNT(*) FROM data_source_grant") == 0,
                "empty data_source_grant");
            require(oneInt(connection, "SELECT COUNT(*) FROM data_source_grant_current") == 0,
                "empty data_source_grant_current");
        }
        MigrateResult second = flyway.migrate();
        require(second.migrationsExecuted == 0, "repeated empty migration should be a no-op");
        System.out.println("empty_schema migrations=" + first.migrationsExecuted
            + " repeated_migrations=" + second.migrationsExecuted);
    }

    private static void checkUpgradeMigration(
        String user, String password, String host, String port, String schema
    ) throws Exception {
        String url = jdbcUrl(host, port, schema);
        Flyway v1 = Flyway.configure()
            .dataSource(url, user, password)
            .locations(MIGRATIONS)
            .target("1")
            .load();
        MigrateResult v1Result = v1.migrate();
        require(v1Result.migrationsExecuted == 1, "upgrade schema should execute V1 first");

        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        String oldHash = encoder.encode("legacy-password");
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            execute(connection,
                "INSERT INTO sys_user (username, password_hash, enabled) VALUES (?, ?, TRUE)",
                "legacy-admin", oldHash);
            long userId = oneLong(connection, "SELECT id FROM sys_user WHERE username = 'legacy-admin'");
            execute(connection,
                "INSERT INTO data_source (name, db_type, host, port, db_name, jdbc_url, username, password_cipher) "
                    + "VALUES ('legacy-mysql', 'mysql', 'db.example', NULL, 'demo', NULL, 'legacy-user', 'cipher')");
            execute(connection,
                "INSERT INTO data_source (name, db_type, host, port, db_name, jdbc_url, username, password_cipher) "
                    + "VALUES ('legacy-starrocks', 'starrocks', 'sr.example', NULL, 'analytics', NULL, 'legacy-user', 'cipher')");
            execute(connection,
                "INSERT INTO data_source (name, db_type, host, port, db_name, jdbc_url, username, password_cipher) "
                    + "VALUES ('legacy-preset-url', 'mysql', 'preset.example', 3307, 'preset', 'jdbc:mysql://already-set', 'u', 'cipher')");
            long mysqlId = oneLong(connection, "SELECT id FROM data_source WHERE name = 'legacy-mysql'");
            long starrocksId = oneLong(connection, "SELECT id FROM data_source WHERE name = 'legacy-starrocks'");
            String keyHash1 = "a".repeat(64);
            String keyHash2 = "b".repeat(64);
            execute(connection,
                "INSERT INTO api_key (name, data_source_id, key_hash, key_prefix, allowed_tables, enabled) "
                    + "VALUES ('legacy-key', ?, ?, 'prefix1', 'a,b', TRUE)",
                mysqlId, keyHash1);
            execute(connection,
                "INSERT INTO api_key (name, data_source_id, key_hash, key_prefix, allowed_tables, enabled) "
                    + "VALUES ('legacy-empty-tables', ?, ?, 'prefix2', NULL, FALSE)",
                starrocksId, keyHash2);

            MigrateResult beforeV6 = Flyway.configure().dataSource(url, user, password)
                .locations(MIGRATIONS).target("5").load().migrate();
            require(beforeV6.migrationsExecuted == 4, "upgrade V1 to V5 first");
            int tokensBeforeV6 = oneInt(connection, "SELECT COUNT(*) FROM api_token");
            MigrateResult v6 = Flyway.configure().dataSource(url, user, password)
                .locations(MIGRATIONS).target("6").load().migrate();
            require(v6.migrationsExecuted == 1, "V5 to V6 should execute one migration");
            require(oneInt(connection, "SELECT COUNT(*) FROM api_token") == tokensBeforeV6, "V6 preserves tokens");
            require(oneInt(connection, "SELECT COUNT(*) FROM api_token_archive") == 0, "V6 does not auto-delete tokens");
            int tokensBeforeV7 = oneInt(connection, "SELECT COUNT(*) FROM api_token");
            Flyway v7 = Flyway.configure()
                .dataSource(url, user, password)
                .locations(MIGRATIONS)
                .target("7")
                .load();
            MigrateResult v7Result = v7.migrate();
            require(v7Result.migrationsExecuted == 1, "V6 to V7 should execute one migration");
            require(oneInt(connection, "SELECT COUNT(*) FROM api_token") == tokensBeforeV7,
                "V7 preserves tokens");
            require(oneInt(connection, "SELECT COUNT(*) FROM data_source_grant") == 0,
                "V7 does not seed grants");
            require("[\"INSERT\",\"SELECT\",\"UPDATE\",\"DELETE\"]".equals(oneString(connection,
                "SELECT allowed_operations_json FROM data_source WHERE name = 'legacy-mysql'")),
                "V7 data source CRUD backfill");
            require(oneInt(connection, "SELECT allow_table_info FROM data_source WHERE name = 'legacy-mysql'") == 0,
                "V7 data source tableInfo default");
            System.out.println("V5_to_V6=PASS token_rows_preserved=true archive_rows=0");
            System.out.println("V6_to_V7=PASS data_source_capabilities_backfilled=true grants_seeded=0");
            int tokensBeforeV8 = oneInt(connection, "SELECT COUNT(*) FROM api_token");
            Flyway v8 = Flyway.configure()
                .dataSource(url, user, password)
                .locations(MIGRATIONS)
                .load();
            MigrateResult v8Result = v8.migrate();
            require(v8Result.migrationsExecuted == 1, "V7 to V8 should execute one migration");
            require(oneInt(connection, "SELECT COUNT(*) FROM api_token") == tokensBeforeV8,
                "V8 preserves legacy tokens");
            require(oneInt(connection, "SELECT COUNT(*) FROM api_token WHERE owner_type = 'ADMIN' "
                + "AND owner_user_id IS NULL AND grant_id IS NULL AND grant_version IS NULL "
                + "AND allow_table_info = FALSE") == tokensBeforeV8,
                "V8 legacy token ownership backfill");
            requireV8TokenIndexes(connection);
            System.out.println("V7_to_V8=PASS legacy_tokens_backfilled_as_admin=true grants_seeded=0");
            require(oneInt(connection,
                "SELECT COUNT(*) FROM admin_settings_state WHERE id = 1 AND version = 0") == 1,
                "upgrade settings state seed");
            requireV5Indexes(connection);

            require(oldHash.equals(oneString(connection, "SELECT password_hash FROM sys_user WHERE id = " + userId)),
                "legacy password hash must be preserved");
            require(encoder.matches("legacy-password",
                    oneString(connection, "SELECT password_hash FROM sys_user WHERE id = " + userId)),
                "legacy password must remain usable");
            require("ADMIN".equals(oneString(connection,
                    "SELECT role FROM sys_user WHERE id = " + userId)), "role backfill");
            require(oneInt(connection, "SELECT must_change_password FROM sys_user WHERE id = " + userId) == 0,
                "must_change_password backfill");
            require(oneInt(connection, "SELECT token_version FROM sys_user WHERE id = " + userId) == 0,
                "token_version backfill");

            long mysqlDriverId = oneLong(connection, "SELECT id FROM jdbc_driver WHERE code = 'mysql'");
            long starrocksDriverId = oneLong(connection, "SELECT id FROM jdbc_driver WHERE code = 'starrocks'");
            require(mysqlDriverId == oneLong(connection,
                "SELECT driver_id FROM data_source WHERE name = 'legacy-mysql'"), "mysql driver bind");
            require(starrocksDriverId == oneLong(connection,
                "SELECT driver_id FROM data_source WHERE name = 'legacy-starrocks'"), "starrocks driver bind");
            String mysqlUrl = oneString(connection,
                "SELECT jdbc_url FROM data_source WHERE name = 'legacy-mysql'");
            require(mysqlUrl.contains("jdbc:mysql://db.example:3306/demo"), "mysql url backfill");
            require(mysqlUrl.contains("serverTimezone=Asia/Shanghai"), "mysql url timezone");
            String starrocksUrl = oneString(connection,
                "SELECT jdbc_url FROM data_source WHERE name = 'legacy-starrocks'");
            require(starrocksUrl.contains("sr.example:9030/analytics"), "starrocks url port backfill");
            require("jdbc:mysql://already-set".equals(oneString(connection,
                "SELECT jdbc_url FROM data_source WHERE name = 'legacy-preset-url'")), "existing url retained");
            require("REQUIRE_TRANSACTION".equals(oneString(connection,
                "SELECT write_policy FROM data_source WHERE name = 'legacy-mysql'")), "write policy default");
            require(oneInt(connection, "SELECT version FROM data_source WHERE name = 'legacy-mysql'") == 0,
                "version default");
            require(oneInt(connection, "SELECT pool_max FROM data_source WHERE name = 'legacy-mysql'") == 5,
                "pool max default");
            require(oneInt(connection, "SELECT max_concurrency FROM data_source WHERE name = 'legacy-mysql'") == 5,
                "max concurrency default");

            require(oneInt(connection, "SELECT COUNT(*) FROM api_token") == 2, "api_key migration count");
            require("legacy-key".equals(oneString(connection,
                "SELECT name FROM api_token WHERE token_hash = '" + keyHash1 + "'")), "api token name");
            require("json".equals(oneString(connection,
                "SELECT input_plugin_code FROM api_token WHERE token_hash = '" + keyHash1 + "'")), "api token plugin");
            require("[\"a\",\"b\"]".equals(oneString(connection,
                "SELECT allowed_tables_json FROM api_token WHERE token_hash = '" + keyHash1 + "'")), "api token tables");
            require("[\"INSERT\"]".equals(oneString(connection,
                "SELECT allowed_operations_json FROM api_token WHERE token_hash = '" + keyHash1 + "'")), "api token ops");
            require("[]".equals(oneString(connection,
                "SELECT allowed_tables_json FROM api_token WHERE token_hash = '" + keyHash2 + "'")), "empty tables");
            require(oneInt(connection,
                "SELECT enabled FROM api_token WHERE token_hash = '" + keyHash2 + "'") == 0, "api token enabled");
            require(oneString(connection,
                "SELECT token_prefix FROM api_token WHERE token_hash = '" + keyHash1 + "'").equals("prefix1"),
                "api token prefix");

            boolean driverFkRejected = false;
            try {
                execute(connection, "UPDATE data_source SET driver_id = 999999 WHERE id = " + mysqlId);
            } catch (SQLException ex) {
                driverFkRejected = true;
            }
            require(driverFkRejected, "data_source.driver_id FK must reject missing driver");
            boolean tokenFkRejected = false;
            try {
                execute(connection,
                    "INSERT INTO api_token (name, data_source_id, token_hash, token_prefix, allowed_tables_json, allowed_operations_json) "
                        + "VALUES ('bad', 999999, '" + "c".repeat(64) + "', 'bad', '[]', '[\"INSERT\"]')");
            } catch (SQLException ex) {
                tokenFkRejected = true;
            }
            require(tokenFkRejected, "api_token.data_source_id FK must reject missing data source");

            MigrateResult repeat = v8.migrate();
            require(repeat.migrationsExecuted == 0, "repeated upgrade migration should be a no-op");
            require("8".equals(v8.info().current().getVersion().getVersion()), "upgrade schema should be at V8");
            System.out.println("upgrade_schema migrations=" + v1Result.migrationsExecuted + "+"
                + (beforeV6.migrationsExecuted + v6.migrationsExecuted + v7Result.migrationsExecuted
                    + v8Result.migrationsExecuted)
                + " repeated_migrations=" + repeat.migrationsExecuted
                + " password_preserved=true");
        }
    }

    private static void requireV5Indexes(Connection connection) throws SQLException {
        String[] indexes = {
            "idx_call_log_status_created",
            "idx_call_log_operation_created",
            "idx_ingest_log_status_created",
            "idx_audit_actor_created",
            "idx_audit_result_created",
            "idx_cleanup_run_started_at"
        };
        for (String index : indexes) {
            require(oneInt(connection,
                "SELECT COUNT(*) FROM information_schema.statistics "
                    + "WHERE table_schema = DATABASE() AND index_name = '" + index + "'") > 0,
                "missing index " + index);
        }
    }

    private static void requireV8TokenIndexes(Connection connection) throws SQLException {
        String[] indexes = {
            "idx_api_token_owner_user",
            "idx_api_token_grant_revoked"
        };
        for (String index : indexes) {
            require(oneInt(connection,
                "SELECT COUNT(*) FROM information_schema.statistics "
                    + "WHERE table_schema = DATABASE() AND index_name = '" + index + "'") > 0,
                "missing index " + index);
        }
    }

    private static String jdbcUrl(String host, String port, String schema) {
        return "jdbc:mysql://" + host + ":" + port + "/" + schema
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }

    private static void execute(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            statement.executeUpdate();
        }
    }

    private static String oneString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            require(resultSet.next(), "query returned no row");
            return resultSet.getString(1);
        }
    }

    private static long oneLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            require(resultSet.next(), "query returned no row");
            return resultSet.getLong(1);
        }
    }

    private static int oneInt(Connection connection, String sql) throws SQLException {
        return (int) oneLong(connection, sql);
    }

    private static String one(Connection connection, String sql) throws SQLException {
        return oneString(connection, sql);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException("CHECK FAILED: " + message);
        }
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("missing env " + name);
        }
        return value;
    }
}
