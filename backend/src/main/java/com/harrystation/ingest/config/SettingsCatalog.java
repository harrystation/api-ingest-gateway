package com.harrystation.ingest.config;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Registered settings whitelist for the administration center. Secrets and
 * settings whose feature is not implemented (for example the reserved
 * metadata cache TTL) are intentionally absent.
 */
final class SettingsCatalog {

    enum ValueKind {
        INT,
        BOOL,
        STRING
    }

    record Definition(
        String key,
        String defaultValue,
        ValueKind kind,
        int min,
        int max
    ) {
    }

    private static final Map<String, Definition> DEFINITIONS = new LinkedHashMap<>();

    static {
        add(ConfigKeys.AUTH_REGISTRATION_ENABLED, "false", ValueKind.BOOL, 0, 0);
        add(ConfigKeys.AUTH_ACCESS_TTL_MINUTES, "30", ValueKind.INT, 1, 1440);
        add(ConfigKeys.AUTH_REFRESH_TTL_DAYS, "7", ValueKind.INT, 1, 365);
        add(ConfigKeys.AUTH_LOGIN_MAX_FAILURES, "5", ValueKind.INT, 1, 100);
        add(ConfigKeys.AUTH_LOGIN_LOCK_MINUTES, "15", ValueKind.INT, 1, 1440);

        add(ConfigKeys.DATA_EXECUTION_MAX_CONCURRENCY, "10", ValueKind.INT, 1, 100);
        add(ConfigKeys.DATA_EXECUTION_QUEUE_CAPACITY, "100", ValueKind.INT, 0, 1000);
        add(ConfigKeys.DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS, "30", ValueKind.INT, 1, 120);
        add(ConfigKeys.DATA_EXECUTION_QUEUE_MEMORY_MB, "64", ValueKind.INT, 1, 1024);
        add(ConfigKeys.DATA_EXECUTION_RETRY_AFTER_SECONDS, "1", ValueKind.INT, 1, 60);
        add(ConfigKeys.DATA_INTAKE_MAX_CONCURRENT, "20", ValueKind.INT, 1, 100);
        add(ConfigKeys.DATA_INTAKE_MEMORY_MB, "64", ValueKind.INT, 1, 1024);
        add(ConfigKeys.DATA_MAX_JSON_BYTES, "5242880", ValueKind.INT, 1, 5_242_880);
        add(ConfigKeys.DATA_MAX_INSERT_ROWS, "1000", ValueKind.INT, 1, 10_000);
        add(ConfigKeys.DATA_SELECT_DEFAULT_LIMIT, "100", ValueKind.INT, 1, 1000);
        add(ConfigKeys.DATA_SELECT_MAX_LIMIT, "1000", ValueKind.INT, 1, 1000);
        add(ConfigKeys.DATA_SELECT_MAX_RESPONSE_BYTES, "5242880", ValueKind.INT, 1, 5_242_880);
        add(ConfigKeys.DATA_STATEMENT_TIMEOUT_SECONDS, "10", ValueKind.INT, 1, 300);
        add(ConfigKeys.DATA_EXECUTION_BUDGET_SECONDS, "15", ValueKind.INT, 1, 120);
        add(ConfigKeys.DATA_SHUTDOWN_DRAIN_SECONDS, "30", ValueKind.INT, 1, 300);
        add(ConfigKeys.SERVER_ASYNC_TIMEOUT_SECONDS, "50", ValueKind.INT, 1, 600);

        add(ConfigKeys.DATASOURCE_DEFAULT_CONCURRENCY, "5", ValueKind.INT, 1, 100);
        add(ConfigKeys.DATASOURCE_POOL_MAX, "5", ValueKind.INT, 1, 100);
        add(ConfigKeys.DATASOURCE_POOL_MIN, "0", ValueKind.INT, 0, 100);

        add(ConfigKeys.DRIVER_UPLOAD_MAX_SIZE_MB, "50", ValueKind.INT, 1, 1024);
        add(ConfigKeys.STORAGE_JDBC_DIR, "plugins/jdbc", ValueKind.STRING, 0, 0);

        add(ConfigKeys.LOG_CALL_RETENTION_DAYS, "30", ValueKind.INT, 1, 3650);
        add(ConfigKeys.LOG_AUDIT_RETENTION_DAYS, "90", ValueKind.INT, 1, 3650);
        add(ConfigKeys.CLEANUP_BATCH_SIZE, "1000", ValueKind.INT, 1, 10_000);
        add(ConfigKeys.CLEANUP_SCHEDULE, "0 30 2 * * *", ValueKind.STRING, 0, 0);
    }

    private SettingsCatalog() {
    }

    private static void add(
        String key,
        String defaultValue,
        ValueKind kind,
        int min,
        int max
    ) {
        DEFINITIONS.put(key, new Definition(key, defaultValue, kind, min, max));
    }

    static Definition find(String key) {
        return DEFINITIONS.get(key);
    }

    static boolean contains(String key) {
        return DEFINITIONS.containsKey(key);
    }

    static Map<String, Definition> definitions() {
        return DEFINITIONS;
    }
}
