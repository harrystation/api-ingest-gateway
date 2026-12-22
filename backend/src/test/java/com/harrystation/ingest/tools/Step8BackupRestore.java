package com.harrystation.ingest.tools;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Step 8 logical, same-server backup/restore drill helper for the gateway
 * metadata schema and its plugin file directory.
 *
 * <p>This is intentionally a logical copy: every base table (including
 * {@code flyway_schema_history}) is recreated with {@code CREATE TABLE ...
 * LIKE}, its rows are copied, and the foreign keys that {@code LIKE} does not
 * copy are recreated afterwards. Views are not copied. It is NOT a replacement
 * for a production backup: production must use mysqldump/xtrabackup (or the
 * managed database equivalent) with a consistent snapshot, off-site encrypted
 * storage, and a secret manager for APP_CRYPTO_KEY/APP_JWT_SECRET.</p>
 *
 * <p>All schema names are restricted to the {@code gateway_step8_} prefix so a
 * typo cannot drop or overwrite an existing schema.</p>
 */
public class Step8BackupRestore {

    private static final Pattern SAFE_SCHEMA = Pattern.compile("^gateway_step8_[a-z0-9_]+$");
    private static final int MAX_SCHEMA_LENGTH = 64;
    private static final String TARGET_TABLE = "STEP8_TARGET_ITEMS";

    private record CopySummary(int tables, long rows, int viewsSkipped, int foreignKeys) {
    }

    private static final class ForeignKeyBuilder {
        private final String table;
        private final String name;
        private final String referencedTable;
        private final String updateRule;
        private final String deleteRule;
        private final List<String> columns = new ArrayList<>();
        private final List<String> referencedColumns = new ArrayList<>();

        private ForeignKeyBuilder(
            String table,
            String name,
            String referencedTable,
            String updateRule,
            String deleteRule
        ) {
            this.table = table;
            this.name = name;
            this.referencedTable = referencedTable;
            this.updateRule = updateRule;
            this.deleteRule = deleteRule;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            usage();
            return;
        }
        String action = args[0];
        try (Connection connection = openServerConnection()) {
            switch (action) {
                case "create" -> create(connection, args);
                case "drop" -> drop(connection, args);
                case "drop-batch" -> dropBatch(connection, args);
                case "exists" -> exists(connection, args);
                case "list" -> list(connection, args);
                case "fixture" -> fixture(connection, args);
                case "backup" -> copy(connection, args, "backup");
                case "restore" -> copy(connection, args, "restore");
                case "relocate" -> relocate(connection, args);
                case "verify-plugins" -> verifyPlugins(connection, args);
                default -> {
                    usage();
                    throw new IllegalArgumentException("unknown action: " + action);
                }
            }
        }
    }

    private static void usage() {
        System.err.println("usage:");
        System.err.println("  create <schema>");
        System.err.println("  drop <schema>");
        System.err.println("  drop-batch <schema> [schema...]");
        System.err.println("  exists <schema>");
        System.err.println("  list <schema>");
        System.err.println("  fixture <schema>");
        System.err.println("  backup <sourceSchema> <backupSchema>");
        System.err.println("  restore <backupSchema> <restoreSchema>");
        System.err.println("  relocate <schema> <oldPathPrefix> <newPathPrefix>");
        System.err.println("  verify-plugins <schema> <expectedStorageRoot>");
    }

    private static void create(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 2);
        String schema = args[1];
        requireSafeSchema(schema);
        if (schemaExists(connection, schema)) {
            throw new IllegalStateException("schema already exists: " + schema);
        }
        createDatabase(connection, schema);
        System.out.println("create_ok=" + schema);
    }

    private static void drop(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 2);
        String schema = args[1];
        requireSafeSchema(schema);
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + schema + "`");
        }
        System.out.println("drop_ok=" + schema);
    }

    private static void dropBatch(Connection connection, String[] args) throws SQLException {
        if (args.length < 2) {
            usage();
            throw new IllegalArgumentException("drop-batch needs at least one schema");
        }
        for (int i = 1; i < args.length; i++) {
            requireSafeSchema(args[i]);
        }
        try (Statement statement = connection.createStatement()) {
            for (int i = 1; i < args.length; i++) {
                statement.execute("DROP DATABASE IF EXISTS `" + args[i] + "`");
            }
        }
        int remaining = 0;
        for (int i = 1; i < args.length; i++) {
            if (schemaExists(connection, args[i])) {
                remaining++;
            }
        }
        System.out.println("dropped=" + (args.length - 1));
        System.out.println("remaining=" + remaining);
        if (remaining != 0) {
            throw new IllegalStateException("some drill schemas still exist after drop");
        }
    }

    private static void exists(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 2);
        String schema = args[1];
        requireSafeSchema(schema);
        System.out.println("schema=" + schema);
        System.out.println("exists=" + (schemaExists(connection, schema) ? "true" : "false"));
    }

    private static void copy(Connection connection, String[] args, String label) throws SQLException {
        requireArgs(args, 3);
        String source = args[1];
        String destination = args[2];
        requireSafeSchema(source);
        requireSafeSchema(destination);
        CopySummary summary = copySchema(connection, source, destination);
        System.out.println(label + "_ok=true");
        System.out.println("source_schema=" + source);
        System.out.println("destination_schema=" + destination);
        System.out.println("tables=" + summary.tables());
        System.out.println("rows=" + summary.rows());
        System.out.println("views_skipped=" + summary.viewsSkipped());
        System.out.println("foreign_keys=" + summary.foreignKeys());
    }

    private static CopySummary copySchema(Connection connection, String source, String destination)
        throws SQLException {
        if (!schemaExists(connection, source)) {
            throw new IllegalStateException("source schema does not exist: " + source);
        }
        if (schemaExists(connection, destination)) {
            throw new IllegalStateException("destination schema already exists: " + destination);
        }
        createDatabase(connection, destination);
        List<String> tables = listBaseTables(connection, source);
        if (tables.isEmpty()) {
            throw new IllegalStateException("source schema has no base tables: " + source);
        }
        for (String table : tables) {
            execute(connection,
                "CREATE TABLE " + tableRef(destination, table) + " LIKE " + tableRef(source, table));
        }
        long totalRows = 0;
        for (String table : tables) {
            List<String> columns = insertableColumns(connection, source, table);
            if (!columns.isEmpty()) {
                String columnList = columns.stream()
                    .map(Step8BackupRestore::quoteIdentifier)
                    .collect(Collectors.joining(", "));
                execute(connection,
                    "INSERT INTO " + tableRef(destination, table)
                        + " (" + columnList + ") SELECT " + columnList
                        + " FROM " + tableRef(source, table));
            }
            long sourceRows = countRows(connection, source, table);
            long copiedRows = countRows(connection, destination, table);
            if (sourceRows != copiedRows) {
                throw new IllegalStateException(
                    "row count mismatch for " + table + ": source=" + sourceRows
                        + " copy=" + copiedRows);
            }
            totalRows += copiedRows;
        }
        int foreignKeys = copyForeignKeys(connection, source, destination);
        verifyCopy(connection, source, destination);
        int viewsSkipped = listViews(connection, source).size();
        return new CopySummary(tables.size(), totalRows, viewsSkipped, foreignKeys);
    }

    private static void verifyCopy(Connection connection, String source, String destination)
        throws SQLException {
        List<String> sourceTables = listBaseTables(connection, source);
        List<String> destinationTables = listBaseTables(connection, destination);
        if (!sourceTables.equals(destinationTables)) {
            throw new IllegalStateException("table list mismatch after copy");
        }
        for (String table : sourceTables) {
            long sourceRows = countRows(connection, source, table);
            long copiedRows = countRows(connection, destination, table);
            if (sourceRows != copiedRows) {
                throw new IllegalStateException("verification row count mismatch for " + table);
            }
        }
        int sourceFks = countForeignKeys(connection, source);
        int destinationFks = countForeignKeys(connection, destination);
        if (sourceFks != destinationFks) {
            throw new IllegalStateException(
                "foreign key count mismatch: source=" + sourceFks + " copy=" + destinationFks);
        }
    }

    private static int copyForeignKeys(Connection connection, String source, String destination)
        throws SQLException {
        String sql = """
            SELECT k.constraint_name, k.table_name, k.column_name,
                   k.referenced_table_name, k.referenced_column_name,
                   rc.update_rule, rc.delete_rule
            FROM information_schema.key_column_usage k
            JOIN information_schema.referential_constraints rc
              ON rc.constraint_schema = k.constraint_schema
             AND rc.constraint_name = k.constraint_name
             AND rc.table_name = k.table_name
            WHERE k.table_schema = ?
              AND k.referenced_table_schema = k.table_schema
              AND k.referenced_table_name IS NOT NULL
            ORDER BY k.table_name, k.constraint_name, k.ordinal_position
            """;
        Map<String, ForeignKeyBuilder> groups = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, source);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String table = rows.getString("table_name");
                    String name = rows.getString("constraint_name");
                    String key = table + "\u0000" + name;
                    ForeignKeyBuilder builder = groups.get(key);
                    if (builder == null) {
                        builder = new ForeignKeyBuilder(
                            table,
                            name,
                            rows.getString("referenced_table_name"),
                            rows.getString("update_rule"),
                            rows.getString("delete_rule"));
                        groups.put(key, builder);
                    }
                    builder.columns.add(rows.getString("column_name"));
                    builder.referencedColumns.add(rows.getString("referenced_column_name"));
                }
            }
        }
        for (ForeignKeyBuilder fk : groups.values()) {
            String columns = fk.columns.stream()
                .map(Step8BackupRestore::quoteIdentifier)
                .collect(Collectors.joining(", "));
            String referencedColumns = fk.referencedColumns.stream()
                .map(Step8BackupRestore::quoteIdentifier)
                .collect(Collectors.joining(", "));
            execute(connection,
                "ALTER TABLE " + tableRef(destination, fk.table)
                    + " ADD CONSTRAINT " + quoteIdentifier(fk.name)
                    + " FOREIGN KEY (" + columns + ") REFERENCES "
                    + tableRef(destination, fk.referencedTable)
                    + " (" + referencedColumns + ")"
                    + " ON DELETE " + fk.deleteRule
                    + " ON UPDATE " + fk.updateRule);
        }
        return groups.size();
    }

    private static void list(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 2);
        String schema = args[1];
        requireSafeSchema(schema);
        if (!schemaExists(connection, schema)) {
            throw new IllegalStateException("schema does not exist: " + schema);
        }
        System.out.println("schema=" + schema);
        List<String> tables = listBaseTables(connection, schema);
        for (String table : tables) {
            System.out.println("table=" + table + " rows=" + countRows(connection, schema, table));
        }
        for (String view : listViews(connection, schema)) {
            System.out.println("view=" + view);
        }
        boolean hasFlyway = tables.contains("flyway_schema_history");
        System.out.println("flyway_history_rows="
            + (hasFlyway ? countRows(connection, schema, "flyway_schema_history") : 0));
        System.out.println("flyway_version="
            + (hasFlyway ? flywayVersion(connection, schema) : "none"));
    }

    private static String flywayVersion(Connection connection, String schema) throws SQLException {
        String sql = "SELECT version FROM " + tableRef(schema, "flyway_schema_history")
            + " WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1";
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : "none";
        }
    }

    private static void fixture(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 2);
        String schema = args[1];
        requireSafeSchema(schema);
        if (!schemaExists(connection, schema)) {
            throw new IllegalStateException("schema does not exist: " + schema);
        }
        execute(connection,
            "CREATE TABLE IF NOT EXISTS " + tableRef(schema, TARGET_TABLE) + " ("
                + "ID BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "CODE VARCHAR(64) NOT NULL UNIQUE, "
                + "NOTE VARCHAR(255), "
                + "CREATED_AT TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + ") ENGINE=InnoDB");
        execute(connection,
            "INSERT IGNORE INTO " + tableRef(schema, TARGET_TABLE)
                + " (CODE, NOTE) VALUES ('STEP8-SEED', 'target business row')");
        System.out.println("fixture_ok=true");
        System.out.println("fixture_table=" + TARGET_TABLE);
        System.out.println("fixture_rows=" + countRows(connection, schema, TARGET_TABLE));
    }

    private static void relocate(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 4);
        String schema = args[1];
        String oldPrefix = args[2];
        String newPrefix = args[3];
        requireSafeSchema(schema);
        if (!schemaExists(connection, schema)) {
            throw new IllegalStateException("schema does not exist: " + schema);
        }
        if (oldPrefix == null || oldPrefix.isEmpty() || newPrefix == null || newPrefix.isEmpty()) {
            throw new IllegalArgumentException("path prefixes must not be empty");
        }
        String sql = "UPDATE " + tableRef(schema, "plugin_file")
            + " SET stored_path = CONCAT(?, SUBSTRING(stored_path, ?))"
            + " WHERE LEFT(stored_path, ?) = ?";
        int updated;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, newPrefix);
            statement.setInt(2, oldPrefix.length() + 1);
            statement.setInt(3, oldPrefix.length());
            statement.setString(4, oldPrefix);
            updated = statement.executeUpdate();
        }
        System.out.println("relocated_rows=" + updated);
    }

    private static void verifyPlugins(Connection connection, String[] args) throws SQLException {
        requireArgs(args, 3);
        String schema = args[1];
        String expectedRoot = args[2];
        requireSafeSchema(schema);
        if (!schemaExists(connection, schema)) {
            throw new IllegalStateException("schema does not exist: " + schema);
        }
        Path root = Path.of(expectedRoot).toAbsolutePath().normalize();
        int total = 0;
        int underRoot = 0;
        int existing = 0;
        int hashMatch = 0;
        String sql = "SELECT id, stored_path, sha256 FROM " + tableRef(schema, "plugin_file")
            + " ORDER BY id";
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                total++;
                String storedPath = rows.getString("stored_path");
                String expectedHash = rows.getString("sha256");
                Path path = Path.of(storedPath).toAbsolutePath().normalize();
                boolean isUnderRoot = path.startsWith(root);
                if (isUnderRoot) {
                    underRoot++;
                }
                if (Files.isRegularFile(path)) {
                    existing++;
                    if (sha256(path).equalsIgnoreCase(expectedHash)) {
                        hashMatch++;
                    }
                }
            }
        }
        System.out.println("plugin_files=" + total);
        System.out.println("plugin_files_under_root=" + underRoot);
        System.out.println("plugin_files_existing=" + existing);
        System.out.println("plugin_files_hash_match=" + hashMatch);
    }

    private static String sha256(Path path) {
        try (InputStream input = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException ex) {
            return "";
        }
    }

    private static List<String> listBaseTables(Connection connection, String schema) throws SQLException {
        return queryStrings(connection,
            "SELECT table_name FROM information_schema.tables"
                + " WHERE table_schema = ? AND table_type = 'BASE TABLE' ORDER BY table_name",
            schema);
    }

    private static List<String> listViews(Connection connection, String schema) throws SQLException {
        return queryStrings(connection,
            "SELECT table_name FROM information_schema.tables"
                + " WHERE table_schema = ? AND table_type = 'VIEW' ORDER BY table_name",
            schema);
    }

    private static List<String> insertableColumns(Connection connection, String schema, String table)
        throws SQLException {
        String sql = "SELECT column_name FROM information_schema.columns"
            + " WHERE table_schema = ? AND table_name = ?"
            + " AND (generation_expression IS NULL OR generation_expression = '')"
            + " ORDER BY ordinal_position";
        List<String> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    columns.add(rows.getString(1));
                }
            }
        }
        return columns;
    }

    private static List<String> queryStrings(Connection connection, String sql, String schema)
        throws SQLException {
        List<String> values = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    values.add(rows.getString(1));
                }
            }
        }
        return values;
    }

    private static int countForeignKeys(Connection connection, String schema) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT COUNT(*) FROM information_schema.referential_constraints"
                + " WHERE constraint_schema = ?")) {
            statement.setString(1, schema);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private static boolean schemaExists(Connection connection, String schema) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
            "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = ?")) {
            statement.setString(1, schema);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getInt(1) > 0;
            }
        }
    }

    private static void createDatabase(Connection connection, String schema) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `" + schema + "`"
                + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        }
    }

    private static long countRows(Connection connection, String schema, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + tableRef(schema, table))) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String tableRef(String schema, String table) {
        return quoteIdentifier(schema) + "." + quoteIdentifier(table);
    }

    private static String quoteIdentifier(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    private static void requireSafeSchema(String schema) {
        if (schema == null
            || schema.length() > MAX_SCHEMA_LENGTH
            || !SAFE_SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException(
                "refusing unsafe schema name (expected gateway_step8_[a-z0-9_]+): " + schema);
        }
    }

    private static void requireArgs(String[] args, int expected) {
        if (args.length != expected) {
            usage();
            throw new IllegalArgumentException("unexpected argument count");
        }
    }

    private static Connection openServerConnection() throws SQLException {
        String host = requireEnv("MYSQL_HOST");
        String port = requireEnv("MYSQL_PORT");
        String user = requireEnv("MYSQL_USER");
        String password = requireEnv("MYSQL_PASSWORD");
        String url = "jdbc:mysql://" + host + ":" + port
            + "/?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
        return DriverManager.getConnection(url, user, password);
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("missing env " + name);
        }
        return value;
    }
}
