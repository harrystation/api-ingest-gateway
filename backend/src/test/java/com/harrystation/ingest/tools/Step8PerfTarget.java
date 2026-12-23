package com.harrystation.ingest.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/**
 * Test-side helper for Step 8 performance and multi-instance drills.
 *
 * <pre>
 * create-target &lt;targetSchema&gt;
 * set-meta-config &lt;metaSchema&gt;
 * hold-lock &lt;targetSchema&gt; &lt;seconds&gt; [stopFile]
 * stats &lt;metaSchema&gt; &lt;sinceIsoInstant&gt; &lt;outputJson&gt;
 * </pre>
 */
public final class Step8PerfTarget {

    private Step8PerfTarget() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("usage: create-target|set-meta-config|hold-lock|stats ...");
        }
        switch (args[0]) {
            case "create-target" -> createTarget(args[1]);
            case "set-meta-config" -> setMetaConfig(args[1]);
            case "hold-lock" -> holdLock(
                args[1],
                Long.parseLong(args[2]),
                args.length > 3 ? args[3] : null);
            case "stats" -> stats(args[1], args[2], args[3]);
            default -> throw new IllegalArgumentException("unknown mode: " + args[0]);
        }
    }

    private static void createTarget(String schema) throws Exception {
        try (Connection connection = DriverManager.getConnection(
            mysqlUrl(schema), env("MYSQL_USER"), env("MYSQL_PASSWORD"));
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS PERF_ITEMS");
            statement.execute("DROP TABLE IF EXISTS PERF_LOCK");
            statement.execute("""
                CREATE TABLE PERF_ITEMS (
                    ID BIGINT PRIMARY KEY,
                    CODE VARCHAR(64) NOT NULL UNIQUE,
                    NAME VARCHAR(255),
                    AMOUNT DECIMAL(12, 2),
                    BIG_VALUE BIGINT,
                    CREATED_AT DATETIME NULL
                ) ENGINE=InnoDB
                """);
            statement.execute("CREATE INDEX idx_perf_items_created_at ON PERF_ITEMS(CREATED_AT)");
            statement.execute("""
                CREATE TABLE PERF_LOCK (
                    ID BIGINT PRIMARY KEY,
                    V INT NOT NULL
                ) ENGINE=InnoDB
                """);
            statement.execute("INSERT INTO PERF_LOCK (ID, V) VALUES (1, 0)");
        }
        try (Connection connection = DriverManager.getConnection(
            mysqlUrl(schema), env("MYSQL_USER"), env("MYSQL_PASSWORD"));
             PreparedStatement insert = connection.prepareStatement(
                 "INSERT INTO PERF_ITEMS (ID, CODE, NAME, AMOUNT, BIG_VALUE, CREATED_AT) "
                     + "VALUES (?, ?, ?, ?, ?, ?)")) {
            connection.setAutoCommit(false);
            Timestamp base = Timestamp.from(Instant.now());
            for (int i = 1; i <= 2000; i++) {
                insert.setLong(1, i);
                insert.setString(2, "seed-" + i);
                insert.setString(3, "seed-name-" + i);
                insert.setBigDecimal(4, new java.math.BigDecimal("123.45"));
                insert.setLong(5, 9_007_199_254_740_993L);
                insert.setTimestamp(6, base);
                insert.addBatch();
                if (i % 200 == 0) {
                    insert.executeBatch();
                }
            }
            insert.executeBatch();
            connection.commit();
        }
        System.out.println("PERF_TARGET_READY=" + schema);
    }

    private static void setMetaConfig(String schema) throws Exception {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("data.execution.max-concurrency", "10");
        values.put("data.execution.queue-capacity", "2");
        values.put("data.execution.queue-timeout-seconds", "1");
        values.put("data.execution.retry-after-seconds", "1");
        values.put("server.async-timeout-seconds", "50");
        values.put("data.execution.queue-memory-mb", "64");
        values.put("data.intake.memory-mb", "64");
        values.put("data.intake.max-concurrent", "20");
        values.put("data.max-json-bytes", "5242880");
        values.put("data.statement-timeout-seconds", "10");
        values.put("data.execution-budget-seconds", "15");
        values.put("data.shutdown-drain-seconds", "30");
        try (Connection connection = DriverManager.getConnection(
            mysqlUrl(schema), env("MYSQL_USER"), env("MYSQL_PASSWORD"));
             PreparedStatement update = connection.prepareStatement(
                 "UPDATE system_config SET config_value = ? WHERE config_key = ?")) {
            connection.setAutoCommit(false);
            for (Map.Entry<String, String> entry : values.entrySet()) {
                update.setString(1, entry.getValue());
                update.setString(2, entry.getKey());
                update.executeUpdate();
            }
            connection.commit();
        }
        System.out.println("PERF_META_CONFIG_READY=" + schema);
    }

    private static void holdLock(String schema, long seconds, String stopFile) throws Exception {
        try (Connection connection = DriverManager.getConnection(
            mysqlUrl(schema), env("MYSQL_USER"), env("MYSQL_PASSWORD"))) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery(
                     "SELECT V FROM PERF_LOCK WHERE ID = 1 FOR UPDATE")) {
                if (!result.next()) {
                    throw new IllegalStateException("PERF_LOCK row 1 missing");
                }
                System.out.println("PERF_LOCK_HELD=" + schema + " seconds=" + seconds);
                System.out.flush();
                long deadline = System.nanoTime() + seconds * 1_000_000_000L;
                while (System.nanoTime() < deadline) {
                    if (stopFile != null && !stopFile.isBlank() && Files.exists(Path.of(stopFile))) {
                        break;
                    }
                    Thread.sleep(200);
                }
            } finally {
                connection.rollback();
            }
        }
        System.out.println("PERF_LOCK_RELEASED=" + schema);
    }

    private static void stats(String schema, String sinceIso, String output) throws Exception {
        Instant since = parseSince(sinceIso).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Map<String, Long>> byOperation = new LinkedHashMap<>();
        List<Long> queue = new ArrayList<>();
        List<Long> execution = new ArrayList<>();
        long total = 0;
        try (Connection connection = DriverManager.getConnection(
            mysqlUrl(schema), env("MYSQL_USER"), env("MYSQL_PASSWORD"));
             PreparedStatement query = connection.prepareStatement(
                 "SELECT operation, status, queue_wait_ms, execution_ms FROM data_call_log "
                     + "WHERE created_at >= ?")) {
            query.setTimestamp(1, Timestamp.from(since));
            try (ResultSet result = query.executeQuery()) {
                while (result.next()) {
                    total++;
                    String operation = result.getString(1) == null ? "UNKNOWN" : result.getString(1);
                    String status = result.getString(2) == null ? "UNKNOWN" : result.getString(2);
                    byStatus.merge(status, 1L, Long::sum);
                    byOperation.computeIfAbsent(operation, key -> new LinkedHashMap<>())
                        .merge(status, 1L, Long::sum);
                    long q = result.getLong(3);
                    if (!result.wasNull()) {
                        queue.add(q);
                    }
                    long e = result.getLong(4);
                    if (!result.wasNull()) {
                        execution.add(e);
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("since", since.toString());
        out.put("requestedSince", sinceIso);
        out.put("total", total);
        out.put("byStatus", byStatus);
        out.put("byOperation", byOperation);
        out.put("queueWaitMs", describe(queue));
        out.put("executionMs", describe(execution));
        Path path = Path.of(output);
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(path.toFile(), out);
        System.out.println("PERF_STATS=" + path.toAbsolutePath());
    }

    /** Compatibility with already-running older PowerShell harnesses (UTC DateTime string). */
    static Instant parseSince(String value) {
        try {
            return Instant.parse(value);
        } catch (java.time.format.DateTimeParseException ex) {
            return java.time.LocalDateTime.parse(value,
                java.time.format.DateTimeFormatter.ofPattern("M/d/uuuu H:mm:ss", java.util.Locale.ROOT)
                    .withResolverStyle(java.time.format.ResolverStyle.STRICT))
                .toInstant(java.time.ZoneOffset.UTC);
        }
    }

    private static Map<String, Object> describe(List<Long> values) {
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", sorted.size());
        result.put("min", sorted.isEmpty() ? null : sorted.get(0));
        result.put("p50", percentile(sorted, 50));
        result.put("p95", percentile(sorted, 95));
        result.put("p99", percentile(sorted, 99));
        result.put("max", sorted.isEmpty() ? null : sorted.get(sorted.size() - 1));
        return result;
    }

    private static Long percentile(List<Long> sorted, int percentile) {
        if (sorted.isEmpty()) {
            return null;
        }
        int index = (int) Math.ceil(percentile / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    private static String mysqlUrl(String schema) {
        return "jdbc:mysql://" + env("MYSQL_HOST") + ":" + env("MYSQL_PORT") + "/" + schema
            + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
            + "&useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=30000";
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("missing environment variable: " + name);
        }
        return value;
    }
}
