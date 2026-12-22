package com.harrystation.ingest.config;

/**
 * Frozen system_config keys for the V1.1 gateway.
 */
public final class ConfigKeys {

    private ConfigKeys() {
    }

    public static final String AUTH_REGISTRATION_ENABLED = "auth.registration.enabled";
    public static final String AUTH_ACCESS_TTL_MINUTES = "auth.access-ttl-minutes";
    public static final String AUTH_REFRESH_TTL_DAYS = "auth.refresh-ttl-days";
    public static final String AUTH_LOGIN_MAX_FAILURES = "auth.login.max-failures";
    public static final String AUTH_LOGIN_LOCK_MINUTES = "auth.login.lock-minutes";

    public static final String DATA_EXECUTION_MAX_CONCURRENCY = "data.execution.max-concurrency";
    public static final String DATA_EXECUTION_QUEUE_CAPACITY = "data.execution.queue-capacity";
    public static final String DATA_EXECUTION_QUEUE_TIMEOUT_SECONDS = "data.execution.queue-timeout-seconds";
    public static final String DATA_EXECUTION_QUEUE_MEMORY_MB = "data.execution.queue-memory-mb";
    public static final String DATA_EXECUTION_RETRY_AFTER_SECONDS = "data.execution.retry-after-seconds";
    public static final String DATA_INTAKE_MAX_CONCURRENT = "data.intake.max-concurrent";
    public static final String DATA_INTAKE_MEMORY_MB = "data.intake.memory-mb";

    public static final String DATA_MAX_JSON_BYTES = "data.max-json-bytes";
    public static final String DATA_MAX_INSERT_ROWS = "data.max-insert-rows";
    public static final String DATA_SELECT_DEFAULT_LIMIT = "data.select.default-limit";
    public static final String DATA_SELECT_MAX_LIMIT = "data.select.max-limit";
    public static final String DATA_SELECT_MAX_RESPONSE_BYTES = "data.select.max-response-bytes";
    public static final String DATA_STATEMENT_TIMEOUT_SECONDS = "data.statement-timeout-seconds";
    public static final String DATA_EXECUTION_BUDGET_SECONDS = "data.execution-budget-seconds";
    public static final String DATA_SHUTDOWN_DRAIN_SECONDS = "data.shutdown-drain-seconds";
    public static final String SERVER_ASYNC_TIMEOUT_SECONDS = "server.async-timeout-seconds";

    public static final String DATASOURCE_DEFAULT_CONCURRENCY = "datasource.default-concurrency";
    public static final String DATASOURCE_POOL_MAX = "datasource.pool-max";
    public static final String DATASOURCE_POOL_MIN = "datasource.pool-min";

    public static final String DRIVER_UPLOAD_MAX_SIZE_MB = "driver.upload.max-size-mb";
    public static final String METADATA_CACHE_TTL_SECONDS = "metadata.cache-ttl-seconds";

    public static final String LOG_CALL_RETENTION_DAYS = "log.call.retention-days";
    public static final String LOG_AUDIT_RETENTION_DAYS = "log.audit.retention-days";
    public static final String CLEANUP_BATCH_SIZE = "cleanup.batch-size";
    public static final String CLEANUP_SCHEDULE = "cleanup.schedule";

    public static final String STORAGE_JDBC_DIR = "storage.jdbc-dir";
}
